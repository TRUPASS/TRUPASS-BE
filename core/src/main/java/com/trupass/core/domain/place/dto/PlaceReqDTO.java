package com.trupass.core.domain.place.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;

public final class PlaceReqDTO {
  private PlaceReqDTO() {}

  /**
   * {@code POST /internal/dev/place-search}. 숙소 좌표 주변 장소를 웹 근거와 함께 찾는다(로컬 확인용).
   *
   * @param cityCode 장소 데이터를 넣은 도시 코드(TYO, OSA, FUK).
   * @param latitude 숙소 위도.
   * @param longitude 숙소 경도.
   * @param request 장소 요청 문장(예: "미술관과 건축물 탐방, 저녁은 조용한 식당"). 비워도 된다.
   * @param revisions 장소 화면의 수정 요청(오래된 것부터). 비워도 된다.
   * @param queries 웹 검색어를 직접 준다. 비우면 요청 문장과 도시 이름으로 만든다(일본 도시는 한국어 1개 + 일본어 명소·음식 2개, 다른 도시는
   *     한국어·영어).
   * @param engine 웹 근거 엔진(searxng | tavily | exa | mock). 비우면 설정값({@code
   *     trupass.clients.place-web-search}).
   * @param perGroup 묶음마다 보여 줄 장소 수(기본 3).
   * @param llm LLM(agent)으로 고를지(기본 true). false면 점수 순으로만 고른다.
   * @param reviewLinks 장소마다 표시 전용 후기를 찾을지(기본 true).
   * @param thumbnails 썸네일이 없는 후기에 원문 {@code og:image}를 채울지(기본 true).
   */
  public record DevSearch(
      @NotBlank @Size(max = 3) String cityCode,
      @NotNull @DecimalMin("-90") @DecimalMax("90") Double latitude,
      @NotNull @DecimalMin("-180") @DecimalMax("180") Double longitude,
      @Size(max = 300) String request,
      @Size(max = 5) List<@NotBlank @Size(max = 300) String> revisions,
      @Size(max = 5) List<@NotNull @Valid Query> queries,
      @Size(max = 20) String engine,
      @Min(1) @Max(5) Integer perGroup,
      Boolean llm,
      Boolean reviewLinks,
      Boolean thumbnails) {}

  /**
   * 웹 검색어 하나.
   *
   * @param language 결과 언어 힌트. 비우면 ko.
   */
  public record Query(
      @NotBlank @Size(max = 200) String text, @Pattern(regexp = "ko|ja|en") String language) {}

  /**
   * {@code POST /searches/{searchId}/versions/{versionNo}/places}. 본문은 비워도 된다.
   *
   * @param revisionRequest 장소 화면 아래 입력창의 수정 요청(예: "조용한 곳 위주로, 라멘집도 넣어 줘"). 앞서 보낸 수정 요청은 이어서 적용되고,
   *     겹치면 나중 요청이 우선한다. 비우면 같은 조건으로 다시 찾는다(처음 추천도 비워서 보낸다).
   */
  public record Recommend(
      @Size(max = 300)
          @Pattern(
              regexp = "[^\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F\\x7F]*",
              message = "수정 요청에 제어 문자는 쓸 수 없습니다.")
          String revisionRequest) {}
}
