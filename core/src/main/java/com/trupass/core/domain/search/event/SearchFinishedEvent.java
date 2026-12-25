package com.trupass.core.domain.search.event;

import com.trupass.core.domain.search.entity.enums.SearchStatus;

/**
 * 검색 버전 하나가 끝났다. 결과를 적는 트랜잭션 안에서 동기로 발행한다. 받는 쪽은 할 일을 같은 트랜잭션에 적어 두기만 하고, 외부 호출은 커밋한 뒤에 한다.
 *
 * @param status {@code COMPLETED} · {@code FAILED} · {@code CANCELED}
 */
public record SearchFinishedEvent(Long searchId, int versionNo, SearchStatus status) {}
