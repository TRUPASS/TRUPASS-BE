package com.trupass.core.domain.document.entity.enums;

/** 메일 발송 상태. */
public enum MailStatus {
  /** 보낼 것이다(다시 시도하는 중도 포함). */
  PENDING,
  /** 발송 서비스가 받았다. 받은편지함에 닿았는지는 알지 못한다. */
  SENT,
  /** 메일 연동이 mock이라 실제로는 보내지 않았다. */
  SIMULATED,
  /** 여러 번 시도했거나 보낼 수 없어 포기했다. */
  FAILED
}
