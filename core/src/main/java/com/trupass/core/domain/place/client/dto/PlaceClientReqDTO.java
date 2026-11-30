package com.trupass.core.domain.place.client.dto;

/** 장소 검색 client에 넘기는 요청. */
public final class PlaceClientReqDTO {
  private PlaceClientReqDTO() {}

  /**
   * 웹 근거 검색.
   *
   * @param query 검색어.
   * @param language 결과 언어 힌트({@code ko} | {@code ja} | {@code en}). 엔진이 언어 필터를 지원하지 않으면 무시한다.
   * @param limit 받을 최대 건수.
   */
  public record WebSearch(String query, String language, int limit) {}

  /**
   * 표시 전용 후기 검색(블로그).
   *
   * @param query 검색어(보통 "도시 장소 이름").
   * @param limit 받을 최대 건수.
   */
  public record ReviewSearch(String query, int limit) {}
}
