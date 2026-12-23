package com.trupass.core.domain.document.entity.enums;

/** 메일을 보내는 까닭. */
public enum MailReason {
  /** 예약이 확정됐다. 주문마다 한 번이다. */
  CONFIRMED,
  /** 사용자가 다시 보내기를 눌렀다. */
  RESEND,
  /** 예약을 취소했고 환불까지 끝났다. 주문마다 한 번이다. */
  CANCELLED,
  /** 출발 일주일 전 안내. 여행마다 한 번이다. */
  REMIND_WEEK,
  /** 출발 하루 전 안내. 여행마다 한 번이다. */
  REMIND_DAY;

  /** 출발 전 안내인가. 화면의 메일 상태와 다시 보내기는 문서 메일만 본다. */
  public boolean isReminder() {
    return this == REMIND_WEEK || this == REMIND_DAY;
  }
}
