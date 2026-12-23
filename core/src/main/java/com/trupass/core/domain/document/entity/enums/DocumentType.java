package com.trupass.core.domain.document.entity.enums;

import java.util.List;

/** 여행 문서. 순서는 화면 · 메일 · 합친 PDF에 나오는 순서다. */
public enum DocumentType {
  RECEIPT("결제 영수증", "receipt"),
  /** 항공권 번호는 판매자가 주지 않아 e-티켓이라고 부르지 않는다. */
  FLIGHT("항공 예약 확정서", "flight"),
  STAY("숙소 예약 확정서", "stay");

  /** 취소한 여행에서 받을 수 있는 문서. 확정서는 더 이상 맞지 않는다. */
  public static final List<DocumentType> AFTER_CANCELLATION = List.of(RECEIPT);

  private final String title;
  private final String fileSuffix;

  DocumentType(String title, String fileSuffix) {
    this.title = title;
    this.fileSuffix = fileSuffix;
  }

  public String title() {
    return title;
  }

  public String fileSuffix() {
    return fileSuffix;
  }
}
