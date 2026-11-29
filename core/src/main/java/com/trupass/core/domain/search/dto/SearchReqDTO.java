package com.trupass.core.domain.search.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

public final class SearchReqDTO {
  private SearchReqDTO() {}

  /**
   * 화면 05의 문장 3개.
   *
   * @param prompt 여행 조건(어디로, 언제, 몇 명, 예산).
   * @param accommodationPrompt 숙소 선호.
   * @param purposePrompt 여행 목적.
   * @param originHint 출발 도시. 비우면 AI가 문장에서 찾고, 그래도 없으면 서울.
   */
  public record Recommend(
      @NotBlank @Size(max = 3000) String prompt,
      @Size(max = 1000) String accommodationPrompt,
      @Size(max = 1000) String purposePrompt,
      @Size(max = 100) String originHint) {}

  /**
   * {@code POST /searches}. 새 검색 화면의 문장 3개.
   *
   * @param flightSentence 항공 문장(어디로, 언제, 몇 명, 예산). 비울 수 없다.
   * @param staySentence 숙소 문장. 빈 문자열은 되지만 null은 안 된다.
   * @param experienceSentence 체험 문장. 빈 문자열은 되지만 null은 안 된다. 체험 검색은 아직 하지 않고 추천 이유에만 쓴다.
   */
  public record Start(
      @NotBlank @Size(max = 500) String flightSentence,
      @NotNull @Size(max = 500) String staySentence,
      @NotNull @Size(max = 500) String experienceSentence) {}

  /**
   * {@code PUT …/combination}. 검색 결과 후보 중 다른 항공·숙소로 바꾼다. 금액은 보내지 않는다(서버가 후보 금액으로 다시 계산한다).
   *
   * @param flightOfferId {@code GET …/offers}의 {@code flights[].flightOfferId}.
   * @param stayOfferId {@code GET …/offers}의 {@code flights[].stays[].stayOfferId}. 고른 항공의 숙소여야 한다.
   * @param addonIds 추가 선택. 아직 없어서 비우거나 빈 배열로 보낸다.
   */
  public record ChangeCombination(
      @NotNull Long flightOfferId, @NotNull Long stayOfferId, List<Long> addonIds) {}

  /**
   * {@code POST /searches/{searchId}/versions}. 결과 화면 아래 입력창의 수정 요청. 처음 문장 3개는 그대로 두고 이 요청을 덧붙여 다시
   * 찾는다.
   *
   * @param revisionRequest 예: "하루 늦게 출발하고 예산은 100만 원으로".
   */
  public record Revise(@NotBlank @Size(max = 500) String revisionRequest) {}
}
