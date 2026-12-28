package com.trupass.core.domain.search.entity.enums;

/** AI 조합 추천의 결과. 검색할 때 정해 저장한다. 나중에 관심사를 바꿔도 예전 결과의 상태는 그대로다. */
public enum AiPickStatus {
  /** 추천 조합이 1개 이상 있다. */
  READY,
  /** AI가 답하지 않았거나 쓸 조합이 없었다. */
  FAILED,
  /** 숙소 조건, 여행 목적, 관심사가 모두 없어 AI를 부르지 않았다. */
  NO_TASTE
}
