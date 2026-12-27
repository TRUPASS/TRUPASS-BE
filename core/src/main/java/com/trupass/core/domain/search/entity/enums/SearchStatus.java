package com.trupass.core.domain.search.entity.enums;

/** 검색 버전 상태. {@code IN_PROGRESS}와 {@code NEEDS_INPUT}(사용자의 답을 기다림)에서만 다른 상태로 바뀐다. 나머지는 끝난 상태다. */
public enum SearchStatus {
  IN_PROGRESS,
  NEEDS_INPUT,
  COMPLETED,
  FAILED,
  CANCELED;

  public boolean isFinished() {
    return this != IN_PROGRESS && this != NEEDS_INPUT;
  }
}
