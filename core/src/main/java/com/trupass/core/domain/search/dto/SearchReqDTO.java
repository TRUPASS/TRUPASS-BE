package com.trupass.core.domain.search.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import org.jspecify.annotations.Nullable;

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
   * @param autoPayment 자동 결제. 켜지 않으면 보내지 않는다.
   * @param askBack true면 목적지나 여행 날짜를 알 수 없을 때 실패로 끝내지 않고 질문을 준다. 보내지 않으면 false다. 자동 결제를 켜면 적용하지
   *     않는다.
   */
  public record Start(
      @NotBlank @Size(max = 500) String flightSentence,
      @NotNull @Size(max = 500) String staySentence,
      @NotNull @Size(max = 500) String experienceSentence,
      @Valid @Nullable AutoPayment autoPayment,
      @Nullable Boolean askBack) {}

  /**
   * 검색이 끝나면 1순위 조합을 메일로 알리고 3분 뒤 자동으로 결제한다.
   *
   * @param travelerIds 탑승객 · 투숙객으로 넣을 여행자. 중복 없이 10명까지.
   * @param personalInfoAgreed 판매자(항공사 · 숙소)에게 여행자 개인정보를 제공하는 데 동의. true여야 한다.
   */
  public record AutoPayment(
      @NotEmpty @Size(max = 10) List<@NotNull Long> travelerIds,
      @NotNull @AssertTrue(message = "판매자에게 개인정보를 제공하는 데 동의해야 자동 결제를 켤 수 있습니다.")
          Boolean personalInfoAgreed) {

    @AssertTrue(message = "같은 여행자를 두 번 넣을 수 없습니다.")
    @JsonIgnore
    public boolean isTravelersDistinct() {
      return travelerIds == null || new HashSet<>(travelerIds).size() == travelerIds.size();
    }
  }

  /**
   * {@code POST …/answers}. 되묻기 질문의 답. 선택지의 값을 그대로 보내거나 직접 고른 값을 보낸다.
   *
   * @param destinationCityCode 지원 도시 코드(예: {@code OSA}).
   * @param departureDate 출발일. 오늘 이후여야 한다.
   * @param returnDate 돌아오는 날. 비우면 2박 3일로 검색한다.
   * @param travelers 인원. 비우면 문장에서 찾은 인원, 그것도 없으면 1명으로 검색한다.
   */
  public record Answer(
      @Nullable @Size(max = 10) String destinationCityCode,
      @Nullable LocalDate departureDate,
      @Nullable LocalDate returnDate,
      @Nullable @Min(1) Integer travelers) {}

  /**
   * {@code PUT …/combination}. 검색 결과 후보 중 다른 항공·숙소로 바꾼다. 금액은 보내지 않는다(서버가 후보 금액으로 다시 계산한다).
   *
   * @param flightOfferId {@code GET …/offers}의 {@code flights[]}나 {@code moreFlights[]}에 있는 항공 id.
   * @param stayOfferId 고른 항공의 {@code stays[]}나 {@code moreStays[]}에 있는 숙소 id.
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
