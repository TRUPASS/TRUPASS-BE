package com.trupass.core.domain.place.client.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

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

  /**
   * LLM 장소 선정(agent {@code POST /api/v1/places/select}). agent(Python)와의 내부 API라 JSON은 snake_case다.
   * agent의 {@code PlaceSelectRequest}와 맞추고, agent는 모르는 칸이 있으면 422로 거절한다.
   *
   * @param city 도시 이름(한국어, 예: 도쿄).
   * @param area 숙소 주변 동네 이름(현지 표기, 예: 上野). 모르면 {@code null}.
   * @param request 여행자가 처음 적은 체험 문장. 비어 있으면 {@code null}.
   * @param revision 장소 화면에서 보낸 수정 요청. 여러 개면 번호를 붙여 줄마다 하나씩, 나중 요청이 아래에 온다. 없으면 {@code null}.
   * @param groups 묶음별 후보(fit → sight → food → shopping). 같은 장소는 묶음이 달라도 같은 key다.
   * @param evidence AI 입력이 허용된 웹 근거만(제목·발췌). 화면 전용 근거(LINK_ONLY)는 보내지 않는다.
   * @param perGroup 묶음마다 고를 최대 수.
   * @param travelerProfile 회원 성향. 회원 정보 입력 전이면 {@code null}이고 요청에서 빠진다.
   */
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record Selection(
      String city,
      String area,
      String request,
      String revision,
      List<SelectionGroup> groups,
      List<SelectionEvidence> evidence,
      @JsonProperty("per_group") int perGroup,
      @JsonProperty("traveler_profile") TravelerProfile travelerProfile) {}

  /**
   * 회원 성향. 체험 문장 · 수정 요청과 부딪히면 그쪽이 먼저다.
   *
   * @param ageGroup 10살 단위 연령대(예: 30). 모르면 {@code null}.
   * @param interests 여행 관심사의 화면 문구(예: "건축 · 도시 산책"). 없으면 빈 목록.
   */
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record TravelerProfile(
      @JsonProperty("age_group") Integer ageGroup, List<String> interests) {}

  /**
   * 화면 묶음 하나와 그 후보.
   *
   * @param key {@code fit} | {@code sight} | {@code food} | {@code shopping}.
   */
  public record SelectionGroup(String key, String title, List<SelectionCandidate> candidates) {}

  /**
   * 후보 장소 하나. 이름·분류·거리만 보내고 좌표·주소·점수는 보내지 않는다.
   *
   * @param key {@code P1}, {@code P2} …(요청마다 새로 붙인다).
   * @param name 현지 이름(대개 일본어).
   * @param nameAlt 괄호에 있던 다른 표기(영문 등).
   * @param distanceMeters 숙소에서 직선거리(미터).
   * @param evidence 이 장소 이름이 나온 근거 번호({@link Selection#evidence}에 있는 번호만).
   */
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record SelectionCandidate(
      String key,
      String name,
      @JsonProperty("name_alt") String nameAlt,
      String category,
      @JsonProperty("distance_m") int distanceMeters,
      List<Integer> evidence) {}

  /**
   * 웹 근거 한 건(검색 API가 준 제목·발췌). 번호는 화면의 근거 번호와 같다.
   *
   * @param site 사이트 호스트(예: ja.wikipedia.org).
   */
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record SelectionEvidence(int no, String title, String snippet, String site) {}

  /** 지도 위의 한 점. */
  public record Point(double latitude, double longitude) {}
}
