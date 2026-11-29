package com.trupass.core.domain.search.service;

/** 검색 버전 행이 저장됐다. 트랜잭션이 커밋된 뒤 {@link SearchRunner}가 받아 검색을 돌린다. */
record SearchStartedEvent(Long versionId) {}
