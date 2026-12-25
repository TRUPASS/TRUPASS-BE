package com.trupass.core.domain.search.event;

/** 사용자가 끝난 검색의 조합을 다른 것으로 바꿨거나 수정 요청을 보냈다. 바꾸는 트랜잭션 안에서 발행한다. */
public record SearchChangedEvent(Long searchId, Change change) {

  public enum Change {
    /** 다른 항공 · 숙소를 골랐다. 같은 조합을 다시 보낸 것은 알리지 않는다. */
    COMBINATION,
    /** 수정 요청으로 새 버전을 만들었다. */
    REVISION
  }
}
