package com.trupass.core.domain.mandate.entity.enums;

/** 결제 권한 상태. */
public enum MandateStatus {
  /** 사용 중. 사용자마다 하나다 */
  ACTIVE,
  /** 유효기간이 지났다 */
  EXPIRED,
  /** 사용자가 폐기했거나 새 권한으로 바뀌었다 */
  REVOKED
}
