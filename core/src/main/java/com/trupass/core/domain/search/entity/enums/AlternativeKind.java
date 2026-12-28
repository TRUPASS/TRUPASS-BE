package com.trupass.core.domain.search.entity.enums;

/** 예산에 맞추려고 바꾼 날짜. AI가 고르지 못하면 이 순서로 찾는다. 이름은 agent의 {@code Action}과 같다. */
public enum AlternativeKind {
  /** 하루 일찍 떠난다. 숙박 수는 그대로다. */
  DEPART_EARLIER("하루 일찍 떠나면 예산 안입니다.", "하루 일찍 떠나는 일정"),
  /** 하루 늦게 떠난다. 숙박 수는 그대로다. */
  DEPART_LATER("하루 늦게 떠나면 예산 안입니다.", "하루 늦게 떠나는 일정"),
  /** 하루 일찍 돌아온다. 떠나는 날은 그대로다. */
  ONE_NIGHT_LESS("1박 줄이면 예산 안입니다.", "1박 줄인 일정");

  private final String title;
  private final String schedule;

  AlternativeKind(String title, String schedule) {
    this.title = title;
    this.schedule = schedule;
  }

  /** 화면에 그대로 보여 줄 문구. */
  public String getTitle() {
    return title;
  }

  /** 진행 과정에 쓰는 일정 이름. "일정"으로 끝나야 조사가 맞는다. */
  public String getSchedule() {
    return schedule;
  }
}
