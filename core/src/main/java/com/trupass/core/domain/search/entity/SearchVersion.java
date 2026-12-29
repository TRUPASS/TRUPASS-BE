package com.trupass.core.domain.search.entity;

import com.trupass.core.domain.search.entity.enums.AiPickStatus;
import com.trupass.core.domain.search.entity.enums.ProgressStep;
import com.trupass.core.domain.search.entity.enums.SearchOrigin;
import com.trupass.core.domain.search.entity.enums.SearchStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 검색 버전 하나. 사용자가 적은 문장 3개, 진행 상태, 문장에서 확정한 조건, 결과 요약을 갖는다.
 *
 * <p>상태는 {@code IN_PROGRESS}에서 {@code COMPLETED}·{@code FAILED}·{@code CANCELED}로 바뀐다. 끝난 버전은 다시
 * 바꾸지 않는다. 되묻기를 켠 검색은 조건이 부족하면 {@code NEEDS_INPUT}에서 답을 기다린다. 조건 칸은 문장 해석(PARSING)이 끝나야 채워진다.
 */
@Entity
@Table(name = "search_versions")
public class SearchVersion {
  private static final String NOTICE_SEPARATOR = "\n";

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "search_id", nullable = false)
  private Long searchId;

  /** 내 검색인지 확인하고, 한 사람이 동시에 하나만 돌리게 막는 데 쓴다(searches.user_id와 같은 값). */
  @Column(name = "user_id", nullable = false)
  private Long userId;

  @Column(name = "version_no", nullable = false)
  private int versionNo;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 16)
  private SearchStatus status;

  @Enumerated(EnumType.STRING)
  @Column(name = "progress_step", nullable = false, length = 16)
  private ProgressStep progressStep;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 16)
  private SearchOrigin origin = SearchOrigin.USER;

  @Column(name = "flight_sentence", nullable = false, length = 500)
  private String flightSentence;

  @Column(name = "stay_sentence", nullable = false, length = 500)
  private String staySentence;

  @Column(name = "experience_sentence", nullable = false, length = 500)
  private String experienceSentence;

  @Column(name = "revision_request", length = 500)
  private String revisionRequest;

  @Column(name = "change_summary", columnDefinition = "TEXT")
  private String changeSummary;

  @Column(name = "origin_city_code", length = 3)
  private String originCityCode;

  @Column(name = "destination_city_code", length = 3)
  private String destinationCityCode;

  /** 화면에 보여 줄 도착 도시 이름(예: 도쿄). */
  @Column(name = "destination_text", length = 100)
  private String destinationText;

  @Column(name = "departure_date")
  private LocalDate departureDate;

  @Column(name = "return_date")
  private LocalDate returnDate;

  private Integer nights;

  @Column(name = "adult_count")
  private Integer adultCount;

  /** 원 단위 예산. 말하지 않았으면 null. */
  @Column(name = "budget_amount")
  private Long budgetAmount;

  /** 리뷰 점수 하한 0–10. */
  @Column(name = "min_review_score", precision = 3, scale = 1)
  private BigDecimal minReviewScore;

  @Column(name = "departure_period", length = 16)
  private String departurePeriod;

  @Column(name = "depart_time_from")
  private LocalTime departTimeFrom;

  @Column(name = "depart_time_to")
  private LocalTime departTimeTo;

  /** 빠진 조건을 채웠거나 조건을 풀었을 때 사용자에게 알릴 문장들. 줄바꿈으로 나눠 저장한다. */
  @Column(columnDefinition = "TEXT")
  private String notices;

  /** AI가 쓴 결과 한 줄 요약. */
  @Column(columnDefinition = "TEXT")
  private String summary;

  /** AI 조합 추천의 결과. 끝나지 않았거나 이 칸이 생기기 전에 끝난 버전이면 null. */
  @Enumerated(EnumType.STRING)
  @Column(name = "ai_pick_status", length = 16)
  private AiPickStatus aiPickStatus;

  /** 항공 검색이 찾은 offer 수(후보로 저장한 수가 아니다). */
  @Column(name = "flight_offer_count")
  private Integer flightOfferCount;

  @Column(name = "stay_offer_count")
  private Integer stayOfferCount;

  @Column(name = "failure_code", length = 32)
  private String failureCode;

  /** 사용자에게 보여 줄 실패 이유. */
  @Column(name = "failure_reason", length = 500)
  private String failureReason;

  /** 조건이 부족할 때 실패로 끝내지 않고 되물을지. */
  @Column(name = "ask_back", nullable = false)
  private boolean askBack;

  /** 검색에 쓴 조건(JSON). 이 칸이 생기기 전에 끝난 검색이면 null. */
  @Column(name = "fixed_criteria", columnDefinition = "TEXT")
  private String fixedCriteria;

  /** 답을 기다리는 동안 보관하는, AI가 해석한 조건(JSON). */
  @Column(name = "pending_requirements", columnDefinition = "TEXT")
  private String pendingRequirements;

  /** 사용자에게 보여 줄 질문(JSON 배열). */
  @Column(name = "pending_questions", columnDefinition = "TEXT")
  private String pendingQuestions;

  /** 되묻기에 사용자가 답한 내용. 답하지 않았으면 null. */
  @Column(name = "answer_text", length = 200)
  private String answerText;

  @Column(name = "asked_at")
  private Instant askedAt;

  @Column(name = "started_at", nullable = false)
  private Instant startedAt;

  /** 항공·숙소 요금을 조회한 시각. */
  @Column(name = "price_checked_at")
  private Instant priceCheckedAt;

  @Column(name = "completed_at")
  private Instant completedAt;

  protected SearchVersion() {}

  public SearchVersion(
      Long searchId,
      Long userId,
      int versionNo,
      String flightSentence,
      String staySentence,
      String experienceSentence,
      boolean askBack,
      Instant now) {
    this.searchId = searchId;
    this.userId = userId;
    this.versionNo = versionNo;
    this.flightSentence = flightSentence;
    this.staySentence = staySentence;
    this.experienceSentence = experienceSentence;
    this.askBack = askBack;
    this.status = SearchStatus.IN_PROGRESS;
    this.progressStep = ProgressStep.PARSING;
    this.startedAt = now;
  }

  /** 수정 요청으로 만든 다음 버전. 처음 문장 3개는 {@code base}에서 그대로 이어받는다. */
  public static SearchVersion revision(
      SearchVersion base, int versionNo, String revisionRequest, Instant now) {
    SearchVersion next =
        new SearchVersion(
            base.searchId,
            base.userId,
            versionNo,
            base.flightSentence,
            base.staySentence,
            base.experienceSentence,
            base.askBack,
            now);
    next.revisionRequest = revisionRequest;
    return next;
  }

  /**
   * 조건부 자동 결제가 다시 하는 검색. 문장은 화면에 보여 주려고 옮기고, 해석하지 않는다.
   *
   * @param fixedCriteria 검색할 조건(JSON). 날짜와 도시가 모두 정해져 있다.
   */
  public static SearchVersion watch(
      SearchVersion base, Long searchId, String fixedCriteria, Instant now) {
    SearchVersion next =
        new SearchVersion(
            searchId,
            base.userId,
            1,
            base.flightSentence,
            base.staySentence,
            base.experienceSentence,
            false,
            now);
    next.origin = SearchOrigin.WATCH;
    next.fixedCriteria = fixedCriteria;
    return next;
  }

  /** 이번 검색에 쓴 조건을 남긴다. */
  public void fixCriteria(String fixedCriteria) {
    this.fixedCriteria = fixedCriteria;
  }

  /** 문장 해석이 끝나 검색에 쓸 조건이 정해졌다. */
  public void applyCriteria(
      String originCityCode,
      String destinationCityCode,
      String destinationText,
      LocalDate departureDate,
      LocalDate returnDate,
      int nights,
      int adultCount,
      Long budgetAmount,
      BigDecimal minReviewScore,
      String departurePeriod,
      LocalTime departTimeFrom,
      LocalTime departTimeTo,
      List<String> notices) {
    this.originCityCode = originCityCode;
    this.destinationCityCode = destinationCityCode;
    this.destinationText = destinationText;
    this.departureDate = departureDate;
    this.returnDate = returnDate;
    this.nights = nights;
    this.adultCount = adultCount;
    this.budgetAmount = budgetAmount;
    this.minReviewScore = minReviewScore;
    this.departurePeriod = departurePeriod;
    this.departTimeFrom = departTimeFrom;
    this.departTimeTo = departTimeTo;
    this.notices = joinNotices(notices);
  }

  public void moveTo(ProgressStep step) {
    this.progressStep = step;
  }

  public void recordFlightOfferCount(int count) {
    this.flightOfferCount = count;
  }

  public void recordStayOfferCount(int count) {
    this.stayOfferCount = count;
  }

  /** 후보를 고르면서 조건을 풀었다면 그 안내를 뒤에 붙인다. */
  public void addNotices(List<String> more) {
    if (more == null || more.isEmpty()) {
      return;
    }
    List<String> all = new ArrayList<>(getNotices());
    all.addAll(more);
    this.notices = joinNotices(all);
  }

  /** 앞 버전과 비교해 바뀐 조건을 한 줄로 남긴다(예: "출발: 12.20 (일) → 12.21 (월)"). 바뀐 게 없으면 null. */
  public void recordChangeSummary(String changeSummary) {
    this.changeSummary = changeSummary;
  }

  /**
   * AI 조합 추천의 결과를 남긴다.
   *
   * @param summary 조합이 없으면 null.
   */
  public void recordAiPicks(AiPickStatus status, String summary) {
    this.aiPickStatus = status;
    this.summary = summary;
  }

  public void complete(Instant priceCheckedAt, Instant now) {
    this.status = SearchStatus.COMPLETED;
    this.priceCheckedAt = priceCheckedAt;
    this.completedAt = now;
  }

  public void fail(String failureCode, String failureReason, Instant now) {
    this.status = SearchStatus.FAILED;
    this.failureCode = failureCode;
    this.failureReason = failureReason;
    this.completedAt = now;
  }

  public void cancel(Instant now) {
    this.status = SearchStatus.CANCELED;
    this.completedAt = now;
  }

  /** 조건이 부족해 멈추고 답을 기다린다. */
  public void askBack(String requirements, String questions, Instant now) {
    this.status = SearchStatus.NEEDS_INPUT;
    this.pendingRequirements = requirements;
    this.pendingQuestions = questions;
    this.askedAt = now;
  }

  /**
   * 답을 받아 멈춘 검색을 다시 진행한다.
   *
   * @param requirements 답을 합친 조건(JSON).
   */
  public void resume(String requirements, String answerText) {
    this.status = SearchStatus.IN_PROGRESS;
    this.pendingRequirements = requirements;
    this.answerText = answerText;
  }

  public boolean isInProgress() {
    return status == SearchStatus.IN_PROGRESS;
  }

  public boolean needsInput() {
    return status == SearchStatus.NEEDS_INPUT;
  }

  public boolean isAskBack() {
    return askBack;
  }

  /** 조건부 자동 결제가 다시 하는 검색인가. */
  public boolean isWatch() {
    return origin == SearchOrigin.WATCH;
  }

  public String getFixedCriteria() {
    return fixedCriteria;
  }

  public String getPendingRequirements() {
    return pendingRequirements;
  }

  public String getPendingQuestions() {
    return pendingQuestions;
  }

  public String getAnswerText() {
    return answerText;
  }

  public Instant getAskedAt() {
    return askedAt;
  }

  private static String joinNotices(List<String> notices) {
    if (notices == null || notices.isEmpty()) {
      return null;
    }
    return String.join(NOTICE_SEPARATOR, notices.stream().map(n -> n.replace('\n', ' ')).toList());
  }

  public List<String> getNotices() {
    if (notices == null || notices.isBlank()) {
      return List.of();
    }
    return Arrays.stream(notices.split(NOTICE_SEPARATOR)).filter(n -> !n.isBlank()).toList();
  }

  public Long getId() {
    return id;
  }

  public Long getSearchId() {
    return searchId;
  }

  public Long getUserId() {
    return userId;
  }

  public int getVersionNo() {
    return versionNo;
  }

  public SearchStatus getStatus() {
    return status;
  }

  public ProgressStep getProgressStep() {
    return progressStep;
  }

  public String getFlightSentence() {
    return flightSentence;
  }

  public String getStaySentence() {
    return staySentence;
  }

  public String getExperienceSentence() {
    return experienceSentence;
  }

  public String getRevisionRequest() {
    return revisionRequest;
  }

  public String getChangeSummary() {
    return changeSummary;
  }

  public String getOriginCityCode() {
    return originCityCode;
  }

  public String getDestinationCityCode() {
    return destinationCityCode;
  }

  public String getDestinationText() {
    return destinationText;
  }

  public LocalDate getDepartureDate() {
    return departureDate;
  }

  public LocalDate getReturnDate() {
    return returnDate;
  }

  public Integer getNights() {
    return nights;
  }

  public Integer getAdultCount() {
    return adultCount;
  }

  public Long getBudgetAmount() {
    return budgetAmount;
  }

  public BigDecimal getMinReviewScore() {
    return minReviewScore;
  }

  public String getDeparturePeriod() {
    return departurePeriod;
  }

  public LocalTime getDepartTimeFrom() {
    return departTimeFrom;
  }

  public LocalTime getDepartTimeTo() {
    return departTimeTo;
  }

  public String getSummary() {
    return summary;
  }

  public AiPickStatus getAiPickStatus() {
    return aiPickStatus;
  }

  public Integer getFlightOfferCount() {
    return flightOfferCount;
  }

  public Integer getStayOfferCount() {
    return stayOfferCount;
  }

  public String getFailureCode() {
    return failureCode;
  }

  public String getFailureReason() {
    return failureReason;
  }

  public Instant getStartedAt() {
    return startedAt;
  }

  public Instant getPriceCheckedAt() {
    return priceCheckedAt;
  }

  public Instant getCompletedAt() {
    return completedAt;
  }
}
