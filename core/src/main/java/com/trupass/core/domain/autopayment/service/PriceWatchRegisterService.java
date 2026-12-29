package com.trupass.core.domain.autopayment.service;

import com.trupass.core.domain.autopayment.dto.PriceWatchReqDTO;
import com.trupass.core.domain.autopayment.dto.PriceWatchResDTO;
import com.trupass.core.domain.autopayment.entity.PriceWatch;
import com.trupass.core.domain.autopayment.entity.PriceWatchSchedule;
import com.trupass.core.domain.autopayment.entity.PriceWatchTerms;
import com.trupass.core.domain.autopayment.entity.TermsSignature;
import com.trupass.core.domain.autopayment.exception.AutoPaymentErrorCode;
import com.trupass.core.domain.checkout.exception.CheckoutErrorCode;
import com.trupass.core.domain.checkout.service.CheckoutDraftService;
import com.trupass.core.domain.mandate.service.MandateAuthorizationService;
import com.trupass.core.domain.search.service.SearchQueryService;
import com.trupass.core.domain.search.service.SearchWatchService;
import com.trupass.core.domain.search.service.SelectedTrip;
import com.trupass.core.domain.traveler.service.TravelerService;
import com.trupass.core.domain.traveler.service.TravelerSnapshot;
import com.trupass.core.domain.user.service.UserService;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.common.Money;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 조건부 자동 결제를 건다. 조건 전체를 적은 원문에 패스키로 서명받고({@link #prepare}), 서명을 확인한 조건을 그대로 저장한다({@link
 * #register}).
 *
 * <p>나중에 사용자 없이 결제하므로, 무엇에 동의했는지 나중에도 증명할 수 있어야 한다. 그래서 서명 원본을 감사 보관소에 남긴 다음에만 저장한다.
 */
@Service
public class PriceWatchRegisterService {
  private static final Logger log = LoggerFactory.getLogger(PriceWatchRegisterService.class);

  private final PriceWatchStore store;
  private final PriceWatchPolicy policy;
  private final TermsSigner signer;
  private final AutoPaymentReservationService reservationService;
  private final UserService userService;
  private final TravelerService travelerService;
  private final MandateAuthorizationService mandateAuthorizationService;
  private final SearchWatchService searchWatchService;
  private final SearchQueryService searchQueryService;
  private final TransactionTemplate transaction;
  private final Clock clock;

  PriceWatchRegisterService(
      PriceWatchStore store,
      PriceWatchPolicy policy,
      TermsSigner signer,
      AutoPaymentReservationService reservationService,
      UserService userService,
      TravelerService travelerService,
      MandateAuthorizationService mandateAuthorizationService,
      SearchWatchService searchWatchService,
      SearchQueryService searchQueryService,
      TransactionTemplate transaction,
      Clock clock) {
    this.store = store;
    this.policy = policy;
    this.signer = signer;
    this.reservationService = reservationService;
    this.userService = userService;
    this.travelerService = travelerService;
    this.mandateAuthorizationService = mandateAuthorizationService;
    this.searchWatchService = searchWatchService;
    this.searchQueryService = searchQueryService;
    this.transaction = transaction;
    this.clock = clock;
  }

  /** 검색에서 읽은 것. 회원 행을 잠그기 전에 읽는다. selectedTrip은 트랜잭션 밖에서 돌아, 안에서 부르면 DB 연결을 두 개 잡는다. */
  private record Source(SearchWatchService.Trip trip, SelectedTrip selected) {}

  /**
   * 조건을 모두 확인하고 서명할 원문과 패스키 옵션을 만든다. DB에는 아무것도 저장하지 않는다.
   *
   * <p>몇 주 뒤에야 알게 되지 않도록, 지금 알 수 있는 문제(결제 권한 · 카드 · 한도 · 인원 · 여권)는 서명받기 전에 모두 거절한다.
   *
   * @throws GeneralException 이미 걸었으면 {@code AUTOPAY409_3}, 기한이 맞지 않으면 {@code AUTOPAY422_2} · {@code
   *     AUTOPAY422_3}, 지금 가격이 이미 목표가 이하면 {@code AUTOPAY422_1}, 밤에 검색하는데 동의하지 않았으면 {@code
   *     AUTOPAY422_4}. 그 밖에는 검색 · 결제 권한 · 카드 · 여행자 · 패스키 오류
   */
  public PriceWatchResDTO.SigningOptions prepare(Long userId, PriceWatchReqDTO.Terms request) {
    PriceWatchSchedule chosen = request.chosenSchedule();
    if (chosen.atNight() && !request.agreedToNight()) {
      throw new GeneralException(AutoPaymentErrorCode.NIGHT_CONSENT_REQUIRED);
    }
    Source source = source(userId, request.searchId(), request.versionNo());
    Money target = Money.krw(request.targetAmount());
    PriceWatchTerms terms =
        new PriceWatchTerms(
            request.searchId(),
            request.versionNo(),
            source.trip().destination(),
            source.trip().departureDate(),
            source.trip().returnDate(),
            target.amount(),
            target.currency(),
            request.deadline(),
            request.travelerIds(),
            policy.spread(chosen, request.agreedToNight()),
            request.chosenWaitMinutes(),
            request.agreedToNight());
    Instant now = allowedAt(userId, terms, source);

    TermsSigner.Prepared prepared =
        signer.prepare(
            SignedKind.PRICE_WATCH,
            userId,
            terms,
            now,
            (id, issuedAt) -> PriceWatchPayload.json(id, userId, issuedAt, terms));
    return new PriceWatchResDTO.SigningOptions(
        prepared.signingRequestId(),
        PriceWatchResDTO.Terms.of(terms),
        prepared.signedPayload(),
        prepared.publicKey(),
        prepared.expiresAt());
  }

  /**
   * 서명을 확인하고 건다. 서명한 뒤 바뀌었을 수 있어 조건을 다시 확인한다.
   *
   * <p>순서: 서명 형식 → 서명 요청(한 번만, 같은 로그인 세션) → 서명 검증 → 조건 확인 → 감사 보관 → 저장. 회원 행을 잠가 같은 회원의 요청과 탈퇴를 한
   * 줄로 세우므로 하나만 걸린다.
   *
   * @throws GeneralException 서명을 확인하지 못하면 {@code AUTOPAY400_1}, 서명 요청이 없으면 {@code AUTOPAY410_1},
   *     원본을 보관하지 못하면 {@code MANDATE500_1}. 그 밖에는 {@link #prepare}와 같다
   */
  public PriceWatchResDTO.PriceWatchInfo register(Long userId, PriceWatchReqDTO.Register request) {
    TermsSigner.Signed<PriceWatchTerms> signed =
        signer.verify(
            SignedKind.PRICE_WATCH,
            userId,
            request.signingRequestId(),
            request.credential(),
            PriceWatchTerms.class);
    PriceWatchTerms terms = signed.terms();
    Source source = source(userId, terms.searchId(), terms.versionNo());
    Instant signedAt = allowedAt(userId, terms, source);
    TermsSignature signature = signer.store(SignedKind.PRICE_WATCH, userId, signed, signedAt);
    PriceWatch saved =
        Objects.requireNonNull(
            transaction.execute(tx -> {
              Instant now = requireAllowed(userId, terms, source);
              return store.register(new PriceWatch(userId, terms, signature, now));
            }));
    log.info("price watch {} registered: passkey={}", saved.getId(), signature.passkeyId());
    return PriceWatchResDTO.PriceWatchInfo.of(saved);
  }

  private Source source(Long userId, Long searchId, int versionNo) {
    return new Source(
        searchWatchService.trip(userId, searchId, versionNo),
        searchQueryService.selectedTrip(userId, searchId, versionNo));
  }

  private Instant allowedAt(Long userId, PriceWatchTerms terms, Source source) {
    return Objects.requireNonNull(transaction.execute(tx -> requireAllowed(userId, terms, source)));
  }

  /** 걸 수 있는지 보고, 확인한 시각을 돌려준다. 잠금을 기다리는 사이 날짜가 바뀔 수 있어 시각은 회원 행을 잠근 뒤에 읽는다. */
  private Instant requireAllowed(Long userId, PriceWatchTerms terms, Source source) {
    userService.lockActiveUser(userId);
    Instant now = clock.instant();
    if (store.watching(userId)) {
      throw new GeneralException(AutoPaymentErrorCode.ALREADY_WATCHING);
    }
    reservationService.requireReady(userId, Optional.empty());
    if (!PriceWatchPolicy.deadlineAllowed(terms.deadline(), terms.departureDate(), now)) {
      throw new GeneralException(AutoPaymentErrorCode.INVALID_DEADLINE);
    }
    requireMandateUntil(userId, terms.deadlineAt());
    mandateAuthorizationService.authorize(
        userId,
        new Money(terms.targetAmount(), terms.currency()),
        AutoPaymentReservationService.CATEGORIES,
        0,
        now);
    if (source.trip().selectedAmount().amount() <= terms.targetAmount()) {
      throw new GeneralException(AutoPaymentErrorCode.TARGET_ALREADY_MET);
    }
    requireTravelers(userId, terms.travelerIds(), source);
    return now;
  }

  private void requireMandateUntil(Long userId, Instant deadlineAt) {
    try {
      mandateAuthorizationService.requireAutoAfterNotice(
          userId, AutoPaymentReservationService.CATEGORIES, deadlineAt.minusSeconds(1));
    } catch (GeneralException e) {
      // 지금은 쓸 수 있는 권한이라는 것을 앞에서 확인했다.
      throw new GeneralException(AutoPaymentErrorCode.DEADLINE_AFTER_MANDATE, e);
    }
  }

  private void requireTravelers(Long userId, List<Long> travelerIds, Source source) {
    SelectedTrip selected = source.selected();
    List<TravelerSnapshot> travelers = travelerService.snapshots(userId, travelerIds);
    if (travelers.size() != source.trip().adults()) {
      throw new GeneralException(CheckoutErrorCode.TRAVELER_COUNT_MISMATCH);
    }
    if (travelers.stream().anyMatch(traveler -> !traveler.hasPassport())) {
      throw new GeneralException(CheckoutErrorCode.PASSPORT_REQUIRED);
    }
    if (travelers.stream()
        .anyMatch(traveler ->
            CheckoutDraftService.passportExpiresBefore(
                traveler.passportExpiresOn(), selected.endsOn(), selected.domestic()))) {
      throw new GeneralException(CheckoutErrorCode.PASSPORT_EXPIRES_DURING_TRIP);
    }
  }
}
