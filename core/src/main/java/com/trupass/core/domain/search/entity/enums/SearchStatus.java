package com.trupass.core.domain.search.entity.enums;

/** 검색 버전 상태. {@code IN_PROGRESS}에서만 다른 상태로 바뀐다. */
public enum SearchStatus {
  IN_PROGRESS,
  COMPLETED,
  FAILED,
  CANCELED;

  public boolean isFinished() {
    return this != IN_PROGRESS;
  }
}
