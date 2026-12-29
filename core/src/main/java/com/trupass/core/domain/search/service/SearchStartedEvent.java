package com.trupass.core.domain.search.service;

import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * 검색 버전 행이 저장됐다. 트랜잭션이 커밋된 뒤 {@link SearchRunner}가 받아 검색을 돌린다.
 *
 * @param freshSince 조건부 자동 결제가 뒤에서 다시 하는 검색이면 이번 회차의 시각. 이보다 먼저 저장한 유료 공급사 가격은 쓰지 않는다. 사용자가 시작한
 *     검색이면 null이다
 */
record SearchStartedEvent(Long versionId, @Nullable Instant freshSince) {

  boolean watch() {
    return freshSince != null;
  }
}
