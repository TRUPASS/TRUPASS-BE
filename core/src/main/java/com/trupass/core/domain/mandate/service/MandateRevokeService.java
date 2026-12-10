package com.trupass.core.domain.mandate.service;

import com.trupass.core.domain.mandate.dto.MandateResDTO;
import com.trupass.core.domain.mandate.entity.Mandate;
import com.trupass.core.domain.mandate.entity.enums.MandateStatus;
import com.trupass.core.domain.mandate.exception.MandateErrorCode;
import com.trupass.core.domain.mandate.repository.MandateRepository;
import com.trupass.core.domain.payment.service.PaymentMethodService;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 결제 권한 폐기. 폐기하면 카드와의 연결도 풀어 카드를 삭제할 수 있게 한다. */
@Service
public class MandateRevokeService {

  private static final Logger log = LoggerFactory.getLogger(MandateRevokeService.class);
  private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

  private final MandateRepository mandateRepository;
  private final PaymentMethodService paymentMethodService;
  private final Clock clock;

  public MandateRevokeService(
      MandateRepository mandateRepository, PaymentMethodService paymentMethodService, Clock clock) {
    this.mandateRepository = mandateRepository;
    this.paymentMethodService = paymentMethodService;
    this.clock = clock;
  }

  /**
   * 내 결제 권한을 폐기한다(REVOKED, 폐기 시각 기록). 권한 행을 잠그고 읽어서, 같은 권한을 동시에 바꾸는 등록 · 폐기 뒤에 커밋된 상태로 판단한다. 이미 승인돼
   * 진행 중인 결제에는 영향을 주지 않는다.
   *
   * @throws GeneralException 없거나 남의 권한이면 {@code MANDATE404_1}, 이미 폐기됐거나 유효기간이 지났으면 {@code
   *     MANDATE409_1}
   */
  @Transactional
  public MandateResDTO.Revoked revoke(Long userId, Long mandateId) {
    Mandate mandate =
        mandateRepository
            .findForUpdate(mandateId, userId)
            .orElseThrow(() -> new GeneralException(MandateErrorCode.MANDATE_NOT_FOUND));
    Instant now = clock.instant();
    LocalDate today = LocalDate.ofInstant(now, SEOUL);
    if (mandate.statusOn(today) != MandateStatus.ACTIVE) {
      throw new GeneralException(MandateErrorCode.MANDATE_ALREADY_CLOSED);
    }
    mandate.close(today, now);
    mandateRepository.save(mandate);
    paymentMethodService.unlinkMandate(userId, mandate.getPaymentMethodId(), mandate.getId());
    log.info("결제 권한 폐기 userId={}, mandateId={}", userId, mandate.getId());
    return MandateResDTO.Revoked.of(mandate);
  }
}
