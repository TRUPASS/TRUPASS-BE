package com.trupass.core.domain.mandate.service;

import com.trupass.core.domain.mandate.dto.MandateResDTO;
import com.trupass.core.domain.mandate.entity.enums.MandateStatus;
import com.trupass.core.domain.mandate.repository.MandateRepository;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 결제 권한 조회. */
@Service
public class MandateQueryService {

  private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

  private final MandateRepository mandateRepository;
  private final Clock clock;

  public MandateQueryService(MandateRepository mandateRepository, Clock clock) {
    this.mandateRepository = mandateRepository;
    this.clock = clock;
  }

  /**
   * 지금 유효한 내 결제 권한. 행이 ACTIVE여도 유효기간이 지났으면 없는 것으로 본다(만료 배치가 없다).
   *
   * @return 유효한 권한이 없으면(미등록 · 만료 · 폐기) {@code registered=false}
   */
  @Transactional(readOnly = true)
  public MandateResDTO.Me me(Long userId) {
    LocalDate today = LocalDate.ofInstant(clock.instant(), SEOUL);
    return mandateRepository
        .findByUserIdAndStatus(userId, MandateStatus.ACTIVE)
        .filter(mandate -> mandate.statusOn(today) == MandateStatus.ACTIVE)
        .map(mandate ->
            MandateResDTO.Me.of(MandateResDTO.Mandate.of(mandate, today, monthlyUsedAmount())))
        .orElseGet(MandateResDTO.Me::none);
  }

  /** 이번 달(한국 날짜) 이 권한으로 결제한 누적 금액. 주문 · 결제 기능이 아직 없어서 0이다. 결제 기능을 만들 때 이번 달 승인 금액 합계로 바꾼다. */
  private long monthlyUsedAmount() {
    return 0;
  }
}
