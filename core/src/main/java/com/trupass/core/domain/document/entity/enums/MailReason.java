package com.trupass.core.domain.document.entity.enums;

/** 메일을 보내는 까닭. */
public enum MailReason {
  /** 예약이 확정됐다. 주문마다 한 번이다. */
  CONFIRMED,
  /** 사용자가 다시 보내기를 눌렀다. */
  RESEND
}
