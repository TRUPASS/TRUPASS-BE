package com.trupass.core.domain.search.service;

/**
 * 검색 버전 행이 저장됐다. 트랜잭션이 커밋된 뒤 {@link SearchRunner}가 받아 검색을 돌린다. {@code watch}면 조건부 자동 결제가 뒤에서 다시 하는
 * 검색이다.
 */
record SearchStartedEvent(Long versionId, boolean watch) {}
