package com.trupass.core.domain.search.service;

import com.trupass.core.domain.search.dto.SearchResDTO;
import com.trupass.core.domain.search.entity.SearchVersion;
import com.trupass.core.domain.search.entity.enums.AlternativeKind;
import com.trupass.core.domain.search.entity.enums.SearchStatus;
import com.trupass.core.domain.search.exception.SearchErrorCode;
import com.trupass.core.domain.search.repository.SearchVersionRepository;
import com.trupass.core.domain.search.service.CandidateSelector.Candidates;
import com.trupass.core.domain.search.service.ResultRanker.RankedResults;
import com.trupass.core.domain.search.service.ResultSearcher.SearchedResults;
import com.trupass.core.domain.trip.client.AgentClient;
import com.trupass.core.domain.trip.client.dto.AgentClientReqDTO;
import com.trupass.core.domain.trip.client.dto.AgentClientResDTO;
import com.trupass.core.domain.trip.exception.TripErrorCode;
import com.trupass.core.domain.user.dto.UserResDTO;
import com.trupass.core.domain.user.service.UserService;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * {@code POST /searches}가 저장한 검색을 뒤에서 돌린다.
 *
 * <p>흐름: 문장 해석(AI) → 조건 저장(FLIGHT) → 항공·숙소 검색과 순위 정하기(항공이 끝나면 STAY, {@link ResultSearcher}) → AI 조합
 * 추천(SUMMARY) → 항공 1–3순위·항공별 숙소 1–3순위·추천 조합·기본 선택(1순위 항공 + 그 1순위 숙소) 저장(COMPLETED). AI 조합 추천은 실패해도
 * 추천 조합 없이 끝까지 가고, 예산 안 조합이 없으면 그사이 날짜를 바꾼 대안도 찾는다({@link BudgetAlternativeFinder}). 다른 단계에서 실패하면
 * 사용자에게 보여 줄 이유와 함께 FAILED로 남긴다.
 *
 * <p>되묻기를 켠 검색은 목적지나 여행 날짜를 알 수 없으면 문장 해석 뒤에 NEEDS_INPUT으로 멈추고 질문을 남긴다({@link
 * SearchQuestionPlanner}).
 *
 * <p>요청 스레드를 붙잡지 않도록 가상 스레드에서 돈다. 동시에 도는 검색 수는 {@value #MAX_CONCURRENT_SEARCHES}개로 묶는다(외부 API·AI 호출
 * 한도). 사용자마다 하나만 돌 수 있고(DB 부분 유니크 인덱스), 하루 횟수는 {@link SearchRateLimiter}가 막는다.
 *
 * <p>서버가 꺼지면 30초까지 마무리를 기다린다. 그래도 남은 검색은 다음에 서버가 뜰 때 {@link StaleSearchCleaner}가 FAILED로 바꾼다.
 */
@Component
public class SearchRunner implements DisposableBean {
  private static final Logger log = LoggerFactory.getLogger(SearchRunner.class);

  static final int MAX_CONCURRENT_SEARCHES = 20;

  /**
   * 조건부 자동 결제 검색의 자리. 끝났다고 적은 뒤 스레드가 끝나기 전일 수 있어 {@link SearchWatchService#MAX_RUNNING}보다 넉넉히 둔다.
   */
  static final int MAX_CONCURRENT_WATCHES = 2 * SearchWatchService.MAX_RUNNING;

  private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
  private static final int MAX_REVISIONS = 4;
  private static final DateTimeFormatter MONTH_DAY = DateTimeFormatter.ofPattern("M월 d일");

  private final SearchVersionRepository versionRepository;
  private final SearchStepWriter writer;
  private final SearchActivityLog activities;
  private final TripRecommendationService recommendationService;
  private final AgentClient agentClient;
  private final SearchCriteriaResolver resolver;
  private final SearchQuestionPlanner questionPlanner;
  private final ResultSearcher resultSearcher;
  private final BudgetAlternativeFinder alternativeFinder;
  private final SearchAutoPayment autoPayment;
  private final UserService userService;
  private final Clock clock;
  private final SimpleAsyncTaskExecutor executor;
  private final SimpleAsyncTaskExecutor watchExecutor;

  /** 끝났지만 실패했다고 적지 못한 검색. 버전 번호 → 까닭. */
  private final Map<Long, Failure> unsavedFailures = new ConcurrentHashMap<>();

  public SearchRunner(
      SearchVersionRepository versionRepository,
      SearchStepWriter writer,
      SearchActivityLog activities,
      TripRecommendationService recommendationService,
      AgentClient agentClient,
      SearchCriteriaResolver resolver,
      SearchQuestionPlanner questionPlanner,
      ResultSearcher resultSearcher,
      BudgetAlternativeFinder alternativeFinder,
      SearchAutoPayment autoPayment,
      UserService userService,
      Clock clock) {
    this.versionRepository = versionRepository;
    this.writer = writer;
    this.activities = activities;
    this.recommendationService = recommendationService;
    this.agentClient = agentClient;
    this.resolver = resolver;
    this.questionPlanner = questionPlanner;
    this.resultSearcher = resultSearcher;
    this.alternativeFinder = alternativeFinder;
    this.autoPayment = autoPayment;
    this.userService = userService;
    this.clock = clock;
    this.executor = executor("search-", MAX_CONCURRENT_SEARCHES);
    // 뒤에서 다시 하는 검색이 사용자 검색의 자리를 쓰지 않게 나눈다.
    this.watchExecutor = executor("search-watch-", MAX_CONCURRENT_WATCHES);
  }

  private static SimpleAsyncTaskExecutor executor(String name, int limit) {
    SimpleAsyncTaskExecutor executor = new SimpleAsyncTaskExecutor(name);
    executor.setVirtualThreads(true);
    executor.setConcurrencyLimit(limit);
    // 한도가 차면 기다리지 않고 거절한다. 기다리면 요청 스레드와 DB 연결을 붙잡는다.
    executor.setRejectTasksWhenLimitReached(true);
    executor.setTaskTerminationTimeout(30_000);
    return executor;
  }

  /** 검색 행이 커밋된 뒤에만 돌린다. 커밋 전에 돌면 다른 트랜잭션에서 행이 안 보인다. */
  @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
  public void onStarted(SearchStartedEvent event) {
    Long versionId = event.versionId();
    try {
      (event.watch() ? watchExecutor : executor).execute(() -> run(versionId, event.freshSince()));
    } catch (TaskRejectedException e) {
      SearchErrorCode reason =
          executor.isActive() ? SearchErrorCode.SEARCH_BUSY : SearchErrorCode.SEARCH_INTERRUPTED;
      log.warn("search {} rejected: {}", versionId, reason.getCode());
      failQuietly(versionId, reason.getCode(), reason.getMessage());
    }
  }

  void run(Long versionId, @Nullable Instant freshSince) {
    long started = System.nanoTime();
    try {
      SearchVersion version = versionRepository.findById(versionId).orElse(null);
      if (version == null || !version.isInProgress()) {
        return;
      }
      execute(version, freshSince);
      log.info("search {} finished in {}ms", versionId, millisSince(started));
    } catch (SearchCanceled e) {
      log.info("search {} canceled by user after {}ms", versionId, millisSince(started));
    } catch (GeneralException e) {
      log.info(
          "search {} failed {} after {}ms",
          versionId,
          e.getErrorCode().getCode(),
          millisSince(started));
      failQuietly(versionId, e.getErrorCode().getCode(), e.getErrorCode().getMessage());
    } catch (RuntimeException e) {
      log.error("search {} failed unexpectedly after {}ms", versionId, millisSince(started), e);
      failQuietly(
          versionId,
          SearchErrorCode.SEARCH_FAILED.getCode(),
          SearchErrorCode.SEARCH_FAILED.getMessage());
    }
  }

  private void execute(SearchVersion version, @Nullable Instant freshSince) {
    Long versionId = version.getId();
    Map<String, Long> timings = new LinkedHashMap<>();

    // 1. 문장 해석. 출발지는 문장에서만 찾는다(없으면 resolver가 서울로 채우고 안내를 남긴다).
    // 수정 요청으로 만든 버전이면 지금까지 반영된 수정 요청을 항공 문장 뒤에 붙인다.
    // 조건부 자동 결제가 다시 하는 검색이면 처음 정한 조건을 그대로 쓴다. 다시 해석하면 "다음 주" 같은 말의 날짜가 바뀐다.
    // 되묻기에 답한 검색이면 답을 합쳐 저장해 둔 조건을 쓰고 AI를 부르지 않는다.
    LocalDate today = LocalDate.now(clock.withZone(SEOUL));
    AgentClientResDTO.Requirements requirements;
    if (version.isWatch()) {
      activities.record(versionId, "정해 둔 조건으로 가격을 다시 확인하는 중입니다.");
      requirements = PendingInputJson.requirements(version.getFixedCriteria());
    } else if (version.getAnswerText() != null) {
      activities.record(versionId, "답해 주신 조건으로 검색을 이어 갑니다.");
      requirements = PendingInputJson.requirements(version.getPendingRequirements());
    } else {
      activities.record(versionId, "문장에서 여행 조건을 찾는 중입니다.");
      requirements = interpret(version);
      if (version.isAskBack()) {
        List<SearchQuestion> questions = questionPlanner.plan(requirements, today);
        if (!questions.isEmpty()) {
          proceed(writer.askBack(versionId, requirements, questions));
          log.info(
              "search {} asks back {}",
              versionId,
              questions.stream().map(SearchQuestion::kind).toList());
          return;
        }
      }
    }
    SearchCriteria criteria = resolver.resolve(requirements, null, today);
    proceed(writer.saveCriteria(versionId, criteria));
    activities.record(versionId, searchingText(criteria));

    // 회원 성향(연령대 · 관심사)은 문장 조건을 보조하는 근거로만 쓴다. 숙소 후보를 고를 때와 AI 추천에 함께 쓴다.
    UserResDTO.TravelPreference preference = travelPreference(version.getUserId());

    // 2. 항공·숙소 검색 → 항공 1–3순위, 항공 일정마다 숙소 1–3순위. 항공이 끝나면 진행 단계를 STAY로 넘긴다.
    SearchedResults searched =
        resultSearcher.search(
            criteria,
            StayTaste.of(criteria, preference == null ? null : preference.interests()),
            freshSince,
            timings,
            flightCount -> {
              proceed(writer.flightsDone(versionId, flightCount));
              if (flightCount > 0) {
                activities.record(versionId, "항공편 " + flightCount + "개를 찾았습니다. 숙소를 확인하는 중입니다.");
              }
            });
    Instant priceCheckedAt = clock.instant();
    proceed(writer.staysDone(versionId, searched.stayOfferCount()));
    RankedResults ranked = searched.ranked();
    if (searched.searchedDayShift() > 0) {
      activities.record(
          versionId, "요청한 날짜의 항공편이 적어 앞뒤 " + searched.searchedDayShift() + "일까지 넓혀 찾았습니다.");
    }
    activities.record(versionId, "숙소 " + searched.stayOfferCount() + "개를 찾았습니다.");

    // 예산 안 조합이 없으면 날짜를 바꿔 다시 찾는다. AI 추천과 동시에 돌려 기다리는 시간을 줄인다.
    CompletableFuture<List<BudgetAlternative>> searchingAlternatives =
        startAlternatives(version, criteria, ranked);

    // 3. AI 조합 추천 → 합계 계산(core). AI에게는 1순위 항공과 일정이 같은 후보만 넘겨 어떤 조합을 골라도 날짜가 맞게 한다.
    // 다시 하는 검색은 가격만 보므로 AI를 부르지 않는다.
    AiPicks picks =
        version.isWatch()
            ? AiPicks.NO_TASTE
            : aiPicks(version, criteria, ranked.forAgent(), preference);

    // 4. 저장하고 끝낸다.
    List<BudgetAlternative> alternatives = searchingAlternatives.join();
    proceed(writer.complete(versionId, criteria, ranked, picks, alternatives, priceCheckedAt));
    log.info(
        "search {} {}→{} {}~{} adults={} flights={}/{} stays={}/{} taste={} widened={}d ai={} options={} alternatives={} timings={}",
        versionId,
        criteria.origin().code(),
        criteria.destination().code(),
        criteria.departureDate(),
        criteria.returnDate(),
        criteria.adults(),
        ranked.flights().size(),
        searched.flightOfferCount(),
        ranked.distinctStays().size(),
        searched.stayOfferCount(),
        ranked.tasteStays().size(),
        ranked.widenedDays(),
        picks.status(),
        picks.options().size(),
        alternatives.stream().map(BudgetAlternative::kind).toList(),
        timings);
  }

  private static String searchingText(SearchCriteria criteria) {
    return "%s, %s부터 %s까지 항공과 숙소를 찾는 중입니다."
        .formatted(
            criteria.destination().nameKo(),
            MONTH_DAY.format(criteria.departureDate()),
            MONTH_DAY.format(criteria.returnDate()));
  }

  /**
   * 자동 결제를 켠 검색은 기본 조합을 바로 결제하러 가고 조건부 자동 결제는 조건을 바꾸지 않으므로 대안을 찾지 않는다. 대안은 덤이라 확인하지 못해도 검색은 끝까지
   * 진행한다.
   */
  private CompletableFuture<List<BudgetAlternative>> startAlternatives(
      SearchVersion version, SearchCriteria criteria, RankedResults ranked) {
    try {
      if (!version.isWatch()
          && !autoPayment.reserved(version.getSearchId(), version.getVersionNo())) {
        return alternativeFinder.start(
            criteria,
            ranked,
            possible -> chooseKinds(version, criteria, possible),
            text -> activities.record(version.getId(), text));
      }
    } catch (RuntimeException e) {
      log.error("search {} budget alternatives skipped", version.getId(), e);
    }
    return CompletableFuture.completedFuture(List.of());
  }

  /** AI 문장 해석. 앞에서 되묻기에 답한 내용과 수정 요청을 항공 문장에 덧붙여, 다시 해석해도 답을 잃지 않게 한다. */
  private AgentClientResDTO.Requirements interpret(SearchVersion version) {
    return agentClient.plan(sentences(version)).requirements();
  }

  /** 예산에 맞추려고 무엇을 바꿔도 되는지 AI가 문장을 보고 고른다. 아는 것을 하나도 고르지 않았으면 고르지 못한 것으로 본다. */
  private List<AlternativeKind> chooseKinds(
      SearchVersion version,
      SearchCriteria criteria,
      Map<AlternativeKind, SearchCriteria> possible) {
    AgentClientReqDTO.Plan sentences = sentences(version);
    List<String> actions =
        agentClient
            .nextActions(
                new AgentClientReqDTO.NextActions(
                    sentences.prompt(),
                    sentences.accommodationPrompt(),
                    sentences.purposePrompt(),
                    criteria.departureDate().toString(),
                    criteria.returnDate().toString(),
                    possible.entrySet().stream()
                        .map(e ->
                            new AgentClientReqDTO.ActionOption(
                                e.getKey().name(),
                                e.getValue().departureDate().toString(),
                                e.getValue().returnDate().toString()))
                        .toList()))
            .actions();
    List<AlternativeKind> kinds =
        actions.stream()
            .flatMap(action -> possible.keySet().stream().filter(k -> k.name().equals(action)))
            .toList();
    if (kinds.isEmpty() && !actions.isEmpty()) {
      throw new GeneralException(TripErrorCode.INVALID_PACKAGE);
    }
    return kinds;
  }

  /** AI에 보낼 문장 3개. 되묻기 답과 수정 요청은 항공 문장에 덧붙인다. */
  private AgentClientReqDTO.Plan sentences(SearchVersion version) {
    List<SearchVersion> history =
        version.getRevisionRequest() == null
            ? List.of()
            : versionRepository.findBySearchIdOrderByVersionNoDesc(version.getSearchId());
    return new AgentClientReqDTO.Plan(
        planPrompt(
            withFirstAnswer(version.getFlightSentence(), history), revisions(version, history)),
        blankToNull(version.getStaySentence()),
        blankToNull(version.getExperienceSentence()),
        null);
  }

  /** 첫 버전의 답은 처음 문장에 빠진 조건이라, 그 버전이 실패·취소됐어도 붙인다. */
  static String withFirstAnswer(String flightSentence, List<SearchVersion> history) {
    return history.stream()
        .filter(v -> v.getRevisionRequest() == null && v.getAnswerText() != null)
        .findFirst()
        .map(v -> flightSentence + "\n\n추가로 답한 조건(위 문장보다 우선한다): " + v.getAnswerText())
        .orElse(flightSentence);
  }

  /**
   * AI 조합 추천. 결과 순위와 기본 조합은 규칙으로 정하므로, 추천이 실패하거나 쓸 조합이 없으면 빈 추천으로 두고 검색은 끝까지 진행한다. 반영할 취향이 없으면 기본
   * 추천과 다를 이유가 없어 AI를 부르지 않는다.
   */
  private AiPicks aiPicks(
      SearchVersion version,
      SearchCriteria criteria,
      Candidates candidates,
      UserResDTO.TravelPreference preference) {
    if (!hasTaste(criteria, preference)) {
      return AiPicks.NO_TASTE;
    }
    activities.record(version.getId(), "AI가 취향에 맞는 조합을 고르는 중입니다.");
    try {
      AgentClientResDTO.Recommend recommendation =
          agentClient.recommend(
              recommendationService.toRecommendRequest(
                  criteria, candidates, TripRecommendationService.toTravelerProfile(preference)));
      List<SearchResDTO.Option> options =
          recommendationService.toOptions(recommendation, candidates, criteria);
      if (!options.isEmpty()) {
        return AiPicks.ready(options, recommendation.summary());
      }
      log.warn("search {} has no usable ai pick", version.getId());
    } catch (GeneralException e) {
      log.warn("search {} ai pick skipped: {}", version.getId(), e.getErrorCode().getCode());
    } catch (RuntimeException e) {
      log.error("search {} ai pick failed unexpectedly", version.getId(), e);
    }
    return AiPicks.FAILED;
  }

  /** 이번 요청의 숙소 조건 · 여행 목적이나 회원 관심사가 하나라도 있는지. 연령대만으로는 취향을 알 수 없다. */
  static boolean hasTaste(SearchCriteria criteria, UserResDTO.TravelPreference preference) {
    boolean stated =
        !criteria.accommodationPreferences().isEmpty()
            || Stream.of(
                    criteria.purpose(), criteria.coreTravelGoal(), criteria.desiredSatisfaction())
                .anyMatch(text -> text != null && !text.isBlank());
    return stated
        || (preference != null
            && preference.interests() != null
            && !preference.interests().isEmpty());
  }

  /**
   * 이 버전까지 쌓인 수정 요청. 앞의 끝난 버전들이 반영한 요청(오래된 것부터)과 이 버전의 요청이다. 실패·취소된 버전의 요청은 넣지 않는다. 요청 뒤에 되묻기로 답한
   * 내용이 있으면 함께 적는다. 첫 검색이면 빈 목록.
   */
  private static List<String> revisions(SearchVersion version, List<SearchVersion> history) {
    if (version.getRevisionRequest() == null) {
      return List.of();
    }
    List<String> revisions = new ArrayList<>();
    history.stream()
        .filter(v -> v.getVersionNo() < version.getVersionNo())
        .filter(v -> v.getStatus() == SearchStatus.COMPLETED)
        .filter(v -> v.getRevisionRequest() != null && !v.getRevisionRequest().isBlank())
        .map(v ->
            v.getAnswerText() == null
                ? v.getRevisionRequest()
                : v.getRevisionRequest() + " (추가로 답한 조건: " + v.getAnswerText() + ")")
        .forEach(revisions::addFirst);
    revisions.add(version.getRevisionRequest());
    return revisions;
  }

  /**
   * AI 문장 해석에 보낼 항공 문장. 수정 요청이 있으면 최근 {@value #MAX_REVISIONS}개를 번호를 붙여 덧붙이고, 나중 요청이 앞 요청과 처음 문장보다
   * 우선한다고 적는다. 에이전트 입력 한도(3000자) 안에 들어가도록 개수를 자른다(문장 500자 + 요청 500자 × 4 + 답변 60자 × 5).
   */
  static String planPrompt(String flightSentence, List<String> revisions) {
    if (revisions.isEmpty()) {
      return flightSentence;
    }
    List<String> recent =
        revisions.subList(Math.max(0, revisions.size() - MAX_REVISIONS), revisions.size());
    StringBuilder prompt =
        new StringBuilder(flightSentence).append("\n\n수정 요청(뒤의 요청이 앞 요청과 위 문장보다 우선한다):");
    for (int i = 0; i < recent.size(); i++) {
      prompt.append("\n").append(i + 1).append(". ").append(recent.get(i));
    }
    return prompt.toString();
  }

  /** 단계 저장이 false면 그 사이에 취소된 것이다. 남은 외부 호출을 하지 않고 멈춘다. */
  private static void proceed(boolean stillInProgress) {
    if (!stillInProgress) {
      throw new SearchCanceled();
    }
  }

  /** 추천에 실을 회원 성향. 회원 정보 입력 전이면 {@code null}이다. 검색 도중 탈퇴했거나 읽지 못하면 성향 없이 추천한다(검색을 실패시키지 않는다). */
  private UserResDTO.TravelPreference travelPreference(Long userId) {
    try {
      return userService.getTravelPreference(userId);
    } catch (GeneralException e) {
      log.info("search traveler profile skipped: code={}", e.getErrorCode().getCode());
      return null;
    } catch (RuntimeException e) {
      log.warn("search traveler profile failed unexpectedly", e);
      return null;
    }
  }

  private void failQuietly(Long versionId, String code, String reason) {
    try {
      writer.fail(versionId, code, reason);
      unsavedFailures.remove(versionId);
    } catch (RuntimeException e) {
      log.error("search {} could not be marked FAILED, will retry", versionId, e);
      unsavedFailures.put(versionId, new Failure(code, reason));
    }
  }

  /**
   * 실행은 끝났는데 DB 장애로 실패를 적지 못한 검색을 다시 적는다. 그대로 두면 진행 중으로 남아 자리를 차지한다. 이 서버가 끝낸 검색만 담겨 있어 아직 도는 검색은
   * 건드리지 않는다. 적기 전에 서버가 꺼지면 다시 뜰 때 {@link StaleSearchCleaner}가 정리한다.
   */
  @Scheduled(initialDelay = 1, fixedDelay = 1, timeUnit = TimeUnit.MINUTES)
  void retryUnsavedFailures() {
    unsavedFailures.forEach((id, failure) -> failQuietly(id, failure.code(), failure.reason()));
  }

  private record Failure(String code, String reason) {}

  private static String blankToNull(String value) {
    return value == null || value.isBlank() ? null : value;
  }

  private static long millisSince(long startedNanos) {
    return (System.nanoTime() - startedNanos) / 1_000_000;
  }

  @Override
  public void destroy() {
    executor.close();
    watchExecutor.close();
  }

  /** 사용자가 취소해서 멈춘다. 실패가 아니다. */
  private static final class SearchCanceled extends RuntimeException {
    SearchCanceled() {
      super(null, null, false, false);
    }
  }
}
