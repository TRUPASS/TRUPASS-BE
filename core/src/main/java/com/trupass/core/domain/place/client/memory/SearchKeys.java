package com.trupass.core.domain.place.client.memory;

/** 메모리 열쇠에 쓰는 검색어 다듬기. 다듬은 것은 열쇠에만 쓰고 공급사에는 받은 검색어를 그대로 넘긴다. */
final class SearchKeys {
  private SearchKeys() {}

  /** 앞뒤 공백을 떼고 연속 공백을 한 칸으로 줄인다. 대소문자는 바꾸지 않는다(검색 결과가 달라질 수 있다). */
  static String of(String query) {
    return query.strip().replaceAll("\\s+", " ");
  }
}
