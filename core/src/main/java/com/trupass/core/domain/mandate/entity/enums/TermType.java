package com.trupass.core.domain.mandate.entity.enums;

/** 결제 권한 유효기간 선택. 시작은 서명한 날(한국 시간)이다. */
public enum TermType {
  /** 6개월. 끝은 시작 + 6개월 - 1일 */
  SIX_MONTHS,
  /** 1년. 끝은 시작 + 1년 - 1일 */
  ONE_YEAR,
  /** 직접 입력. 끝은 오늘부터 1년 이내({@link #ONE_YEAR}의 끝까지) */
  CUSTOM
}
