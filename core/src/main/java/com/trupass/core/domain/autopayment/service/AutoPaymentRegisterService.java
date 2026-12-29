package com.trupass.core.domain.autopayment.service;

import com.trupass.core.domain.autopayment.dto.AutoPaymentReqDTO;
import com.trupass.core.domain.autopayment.dto.AutoPaymentResDTO;
import com.trupass.core.domain.autopayment.entity.TermsSignature;
import com.trupass.core.domain.autopayment.exception.AutoPaymentErrorCode;
import com.trupass.core.domain.search.dto.SearchReqDTO;
import com.trupass.core.domain.search.service.SearchAutoPayment;
import com.trupass.core.domain.search.service.SearchSentences;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.common.Money;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 검색하면서 자동 결제를 켠다. 조건 전체를 적은 원문에 패스키로 서명받고({@link #prepare}), 서명을 확인한 조건을 검색과 함께 저장한다({@link
 * #approve}).
 */
@Service
public class AutoPaymentRegisterService implements SearchAutoPayment {
  private static final Logger log = LoggerFactory.getLogger(AutoPaymentRegisterService.class);

  private final AutoPaymentReservationService reservationService;
  private final AutoPaymentStore store;
  private final TermsSigner signer;
  private final TransactionTemplate transaction;
  private final Clock clock;

  AutoPaymentRegisterService(
      AutoPaymentReservationService reservationService,
      AutoPaymentStore store,
      TermsSigner signer,
      TransactionTemplate transaction,
      Clock clock) {
    this.reservationService = reservationService;
    this.store = store;
    this.signer = signer;
    this.transaction = transaction;
    this.clock = clock;
  }

  /**
   * 켤 수 있는지 확인하고 서명할 원문과 패스키 옵션을 만든다. DB에는 아무것도 저장하지 않고 하루 검색 횟수도 세지 않는다.
   *
   * @throws GeneralException 켤 수 없는 까닭({@link AutoPaymentReservationService#requireAvailable})과 패스키
   *     오류
   */
  public AutoPaymentResDTO.SigningOptions prepare(Long userId, AutoPaymentReqDTO.Terms request) {
    Allowed allowed = allowed(userId, request.travelerIds());
    // 최대 금액은 따로 받지 않는다. 등록한 결제 권한의 1회 한도에 서명한다.
    AutoPaymentTerms terms =
        new AutoPaymentTerms(
            new SearchSentences(
                request.flightSentence(), request.staySentence(), request.experienceSentence()),
            request.travelerIds(),
            allowed.perPaymentLimit(),
            Money.KRW,
            request.chosenWaitMinutes());
    TermsSigner.Prepared prepared =
        signer.prepare(
            SignedKind.AUTO_PAYMENT,
            userId,
            terms,
            allowed.at(),
            (id, issuedAt) -> AutoPaymentPayload.json(id, userId, issuedAt, terms));
    return new AutoPaymentResDTO.SigningOptions(
        prepared.signingRequestId(),
        new AutoPaymentResDTO.Terms(
            terms.sentences().flight(),
            terms.sentences().stay(),
            terms.sentences().experience(),
            terms.travelerIds(),
            terms.maxAmount(),
            terms.currency(),
            terms.waitMinutes()),
        prepared.signedPayload(),
        prepared.publicKey(),
        prepared.expiresAt());
  }

  /**
   * {@inheritDoc}
   *
   * <p>순서: 서명 형식 → 서명 요청(한 번만, 같은 로그인 세션) → 서명 검증 → 문장 대조 → 조건 확인 → 감사 보관. 조건은 저장하는 트랜잭션에서 다시 본다.
   *
   * @throws GeneralException 서명을 확인하지 못했거나 다른 문장에 한 서명이면 {@code AUTOPAY400_1}, 서명 요청이 없으면 {@code
   *     AUTOPAY410_1}, 원본을 보관하지 못하면 {@code MANDATE500_1}. 그 밖에는 {@link #prepare}와 같다
   */
  @Override
  public Approval approve(
      Long userId, SearchSentences sentences, SearchReqDTO.AutoPayment request) {
    TermsSigner.Signed<AutoPaymentTerms> signed =
        signer.verify(
            SignedKind.AUTO_PAYMENT,
            userId,
            request.signingRequestId(),
            request.credential(),
            AutoPaymentTerms.class);
    AutoPaymentTerms terms = signed.terms();
    if (!terms.sentences().equals(sentences)) {
      throw new GeneralException(AutoPaymentErrorCode.INVALID_SIGNATURE);
    }
    Instant signedAt = allowed(userId, terms.travelerIds()).at();
    TermsSignature signature = signer.store(SignedKind.AUTO_PAYMENT, userId, signed, signedAt);
    return new Approval() {
      @Override
      public void requireAvailable() {
        reservationService.requireAvailable(userId, terms.travelerIds());
      }

      @Override
      public Long reserve(Long searchId, int versionNo) {
        Long id = store.reserve(userId, searchId, versionNo, terms, signature).getId();
        log.info("auto payment {} reserved: passkey={}", id, signature.passkeyId());
        return id;
      }
    };
  }

  @Override
  public boolean reserved(Long searchId, int versionNo) {
    return store.find(searchId, versionNo).isPresent();
  }

  /** 켤 수 있다고 확인한 시각과 그때 결제 권한의 1회 한도. */
  private record Allowed(Instant at, long perPaymentLimit) {}

  private Allowed allowed(Long userId, List<Long> travelerIds) {
    return Objects.requireNonNull(
        transaction.execute(tx -> {
          long limit = reservationService.requireAvailable(userId, travelerIds).perPaymentLimit();
          return new Allowed(clock.instant(), limit);
        }));
  }
}
