package com.trupass.core.domain.search.entity.enums;

/** 검색을 시작한 쪽. */
public enum SearchOrigin {
  /** 사용자가 직접 시작했다. 한 사람이 동시에 하나만 돌릴 수 있고 하루 횟수를 센다. */
  USER,
  /** 조건부 자동 결제가 저장한 조건으로 다시 검색한다. 최근 검색에 나오지 않는다. */
  WATCH
}
