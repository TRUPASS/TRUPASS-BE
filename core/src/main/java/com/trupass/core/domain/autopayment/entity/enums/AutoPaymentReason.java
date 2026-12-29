package com.trupass.core.domain.autopayment.entity.enums;

/** 자동 결제가 결제하지 않고 끝난 까닭. 화면이 이 값으로 문장을 고른다. */
public enum AutoPaymentReason {
  // ---- 조건이 맞지 않았다(SKIPPED, 결제 직전 확인에서 걸리면 FAILED)

  /** 검색이 실패했다. */
  SEARCH_FAILED,
  /** 문장에서 읽은 인원과 고른 여행자 수가 다르다. */
  TRAVELER_COUNT_MISMATCH,
  /** 고른 여행자나 여권 정보를 지웠다. */
  TRAVELER_CHANGED,
  /** 여행이 끝나기 전에 만료되는 여권이 있다. */
  PASSPORT_EXPIRES,
  /** 확정 금액이 적은 예산을 넘는다. */
  OVER_BUDGET,
  /** 확정 금액이 켤 때 고른 최대 금액을 넘는다. */
  OVER_MAX_AMOUNT,
  /** 확정 금액이 조건부 자동 결제의 목표가를 넘는다. */
  OVER_TARGET,
  /** 결제 권한의 1회 한도를 넘는다. */
  OVER_PAYMENT_LIMIT,
  /** 결제 권한의 월 한도를 넘는다. */
  OVER_MONTHLY_LIMIT,
  /** 결제 권한이 없거나, 폐기 · 만료됐거나, 자동 결제를 허락하지 않는다. */
  MANDATE_UNAVAILABLE,
  /** 결제할 카드를 쓸 수 없다. */
  CARD_UNAVAILABLE,
  /** 같은 날짜에 확정된 여행이 있다. */
  DATE_CONFLICT,
  /** 판매자 견적을 받지 못했다. */
  QUOTE_FAILED,
  /** 견적이 결제할 시각까지 남지 않고 만료된다. */
  QUOTE_TOO_SHORT,
  /** 밤(23시~8시)에 결제하게 되는데 사용자가 동의하지 않았다. */
  NIGHT_NOT_AGREED,
  /** 저장된 조건이 사용자가 서명한 조건과 다르거나 서명한 기록이 없다. */
  TERMS_NOT_SIGNED,
  /** 기한 안에 안내 메일을 보내지 못했다. */
  NOTICE_NOT_SENT,
  /** 서버에서 자동 결제를 껐다. */
  FEATURE_OFF,

  // ---- 사용자가 한 일로 멈췄다(CANCELLED)

  /** 결제하기 전에 견적이 만료됐다. */
  QUOTE_EXPIRED,
  /** 다른 주문을 결제하는 중이었다. */
  OTHER_PAYMENT_RUNNING,
  /** 카드 결제가 승인되지 않았다. */
  CARD_DECLINED,
  /** 항공이나 숙소를 예약하지 못했다. */
  BOOKING_FAILED,
  /** 자동으로 끝내지 못해 운영자가 확인한다. */
  UNDER_REVIEW,
  /** 그 밖의 까닭으로 결제하지 못했다. */
  PAYMENT_FAILED,

  /** 화면에서 멈췄다. */
  USER,
  /** 메일 링크로 멈췄다. */
  MAIL_LINK,
  /** 검색을 취소했다. */
  SEARCH_CANCELED,
  /** 조합을 바꿨다. */
  COMBINATION_CHANGED,
  /** 수정 요청을 보냈다. */
  REVISION_REQUESTED,
  /** 직접 결제를 시작했다. */
  DIRECT_PAYMENT,
  /** 탈퇴했다. */
  WITHDRAWN;
}
