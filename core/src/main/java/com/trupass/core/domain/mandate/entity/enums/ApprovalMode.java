package com.trupass.core.domain.mandate.entity.enums;

/** 결제 권한 안에서 결제할 때 본인 확인을 어떻게 하는지. */
public enum ApprovalMode {
  /** 결제마다 패스키로 본인 확인 */
  PASSKEY_EVERY_PAYMENT,
  /** 한도 안의 결제는 본인 확인 없이 진행. 자동 결제에 동의한 것은 아니다. */
  AUTO_WITHIN_LIMIT,
  /** 조합을 메일로 알리고 3분 뒤 자동 결제. 직접 결제할 때는 패스키로 본인 확인을 받는다. */
  AUTO_AFTER_NOTICE;

  /** 사용자가 직접 결제할 때 패스키 본인 확인을 받는가. */
  public boolean passkeyRequired() {
    return this != AUTO_WITHIN_LIMIT;
  }
}
