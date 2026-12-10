package com.trupass.core.domain.mandate.entity.enums;

/** 결제 권한 안에서 결제할 때 본인 확인을 어떻게 하는지. */
public enum ApprovalMode {
  /** 결제마다 패스키로 본인 확인 */
  PASSKEY_EVERY_PAYMENT,
  /** 한도 안의 결제는 본인 확인 없이 진행 */
  AUTO_WITHIN_LIMIT
}
