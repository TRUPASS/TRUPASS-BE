package com.trupass.core.domain.mandate.service;

import java.time.Instant;

/**
 * 결제 권한 화면에 보여 줄 사용액. 주문은 checkout에 있고 checkout이 mandate를 쓰므로, 서로 부르지 않게 여기서는 인터페이스만 두고 checkout이
 * 구현한다.
 */
public interface MandateUsage {

  /**
   * {@code now}가 속한 달(한국 시간)에 회원이 승인한 결제 금액의 합(원). 월 한도를 검사할 때 쓰는 값과 같다: 결제 권한을 새로 등록해도 이어서 세고, 취소해
   * 돌려준 돈은 뺀다.
   */
  long usedThisMonth(Long userId, Instant now);
}
