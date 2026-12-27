package com.trupass.core.domain.search.entity.enums;

/** 예산에 맞추려고 바꾼 날짜. */
public enum AlternativeKind {
  /** 하루 일찍 떠난다. 숙박 수는 그대로다. */
  DEPART_EARLIER("하루 일찍 떠나면 예산 안입니다."),
  /** 하루 늦게 떠난다. 숙박 수는 그대로다. */
  DEPART_LATER("하루 늦게 떠나면 예산 안입니다."),
  /** 하루 일찍 돌아온다. 떠나는 날은 그대로다. */
  ONE_NIGHT_LESS("1박 줄이면 예산 안입니다.");

  private final String title;

  AlternativeKind(String title) {
    this.title = title;
  }

  /** 화면에 그대로 보여 줄 문구. */
  public String getTitle() {
    return title;
  }
}
