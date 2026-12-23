package com.trupass.core.domain.mandate.service;

import com.trupass.core.domain.mandate.dto.MandateResDTO;
import com.trupass.core.domain.mandate.entity.Mandate;
import com.trupass.core.domain.mandate.entity.enums.MandateStatus;
import com.trupass.core.domain.mandate.exception.MandateErrorCode;
import com.trupass.core.domain.mandate.repository.MandateRepository;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 결제 권한 조회. */
@Service
public class MandateQueryService {

  private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

  private final MandateRepository mandateRepository;
  private final MandateUsage mandateUsage;
  private final Clock clock;

  public MandateQueryService(
      MandateRepository mandateRepository, MandateUsage mandateUsage, Clock clock) {
    this.mandateRepository = mandateRepository;
    this.mandateUsage = mandateUsage;
    this.clock = clock;
  }

  /**
   * 지금 유효한 내 결제 권한. 행이 ACTIVE여도 유효기간이 지났으면 없는 것으로 본다(만료 배치가 없다).
   *
   * @return 유효한 권한이 없으면(미등록 · 만료 · 폐기) {@code registered=false}
   */
  @Transactional(readOnly = true)
  public MandateResDTO.Me me(Long userId) {
    Instant now = clock.instant();
    LocalDate today = LocalDate.ofInstant(now, SEOUL);
    return mandateRepository
        .findByUserIdAndStatus(userId, MandateStatus.ACTIVE)
        .filter(mandate -> mandate.statusOn(today) == MandateStatus.ACTIVE)
        .map(mandate ->
            MandateResDTO.Me.of(
                MandateResDTO.Mandate.of(mandate, today, mandateUsage.usedThisMonth(userId, now))))
        .orElseGet(MandateResDTO.Me::none);
  }

  /**
   * 내 결제 권한 한 건(권한 증명서). 폐기 · 만료된 권한도 돌려준다(지난 주문의 승인 근거 확인용). 서명 원문은 주고 서명 값은 주지 않는다.
   *
   * @throws GeneralException 없거나 남의 권한이면 {@code MANDATE404_1}
   */
  @Transactional(readOnly = true)
  public MandateResDTO.Certificate certificate(Long userId, Long mandateId) {
    Mandate mandate =
        mandateRepository
            .findByIdAndUserId(mandateId, userId)
            .orElseThrow(() -> new GeneralException(MandateErrorCode.MANDATE_NOT_FOUND));
    Instant now = clock.instant();
    LocalDate today = LocalDate.ofInstant(now, SEOUL);
    return MandateResDTO.Certificate.of(
        MandateResDTO.Mandate.of(mandate, today, mandateUsage.usedThisMonth(userId, now)),
        passkeyDeviceName(),
        mandate.getSignedPayload());
  }

  /** 서명에 쓴 패스키의 기기 이름. 패스키에 이름을 저장하지 않아 아직 null이다. 패스키에 이름이 생기면 채운다. */
  private @Nullable String passkeyDeviceName() {
    return null;
  }
}
