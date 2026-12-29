package com.trupass.core.domain.autopayment.service;

import com.trupass.core.domain.autopayment.dto.AutoPaymentReqDTO;
import com.trupass.core.domain.autopayment.dto.AutoPaymentResDTO;
import com.trupass.core.domain.search.service.SearchSentences;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.common.Money;
import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** 검색하면서 자동 결제를 켠다. 조건 전체를 적은 원문에 패스키로 서명받는다({@link TermsSigner}). */
@Service
public class AutoPaymentRegisterService {
  private final AutoPaymentReservationService reservationService;
  private final TermsSigner signer;
  private final TransactionTemplate transaction;
  private final Clock clock;

  AutoPaymentRegisterService(
      AutoPaymentReservationService reservationService,
      TermsSigner signer,
      TransactionTemplate transaction,
      Clock clock) {
    this.reservationService = reservationService;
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
    Money max = Money.krw(request.maxAmount());
    AutoPaymentTerms terms =
        new AutoPaymentTerms(
            new SearchSentences(
                request.flightSentence(), request.staySentence(), request.experienceSentence()),
            request.travelerIds(),
            max.amount(),
            max.currency(),
            request.chosenWaitMinutes());
    Instant now = allowedAt(userId, terms);
    TermsSigner.Prepared prepared =
        signer.prepare(
            SignedKind.AUTO_PAYMENT,
            userId,
            terms,
            now,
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

  private Instant allowedAt(Long userId, AutoPaymentTerms terms) {
    return Objects.requireNonNull(
        transaction.execute(tx -> {
          reservationService.requireAvailable(userId, terms);
          return clock.instant();
        }));
  }
}
