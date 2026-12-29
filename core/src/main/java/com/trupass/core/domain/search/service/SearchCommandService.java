package com.trupass.core.domain.search.service;

import com.trupass.core.domain.search.dto.SearchReqDTO;
import com.trupass.core.domain.search.dto.SearchResDTO;
import com.trupass.core.domain.search.entity.Search;
import com.trupass.core.domain.search.entity.SearchVersion;
import com.trupass.core.domain.search.entity.enums.SearchOrigin;
import com.trupass.core.domain.search.entity.enums.SearchStatus;
import com.trupass.core.domain.search.event.SearchChangedEvent;
import com.trupass.core.domain.search.event.SearchFinishedEvent;
import com.trupass.core.domain.search.exception.SearchErrorCode;
import com.trupass.core.domain.search.repository.SearchRepository;
import com.trupass.core.domain.search.repository.SearchVersionRepository;
import com.trupass.core.domain.trip.client.dto.AgentClientResDTO;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/** 검색 시작·수정 요청·취소. 검색 자체는 {@link SearchRunner}가 커밋 뒤에 돌린다. */
@Service
public class SearchCommandService {
  private static final int FIRST_VERSION = 1;

  private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

  private final SearchRepository searchRepository;
  private final SearchVersionRepository versionRepository;
  private final SearchVersionFinder finder;
  private final SearchRateLimiter rateLimiter;
  private final SearchAutoPayment autoPayment;
  private final CityCatalog cities;
  private final SearchCriteriaResolver resolver;
  private final ApplicationEventPublisher events;
  private final TransactionTemplate transaction;
  private final Clock clock;

  public SearchCommandService(
      SearchRepository searchRepository,
      SearchVersionRepository versionRepository,
      SearchVersionFinder finder,
      SearchRateLimiter rateLimiter,
      SearchAutoPayment autoPayment,
      CityCatalog cities,
      SearchCriteriaResolver resolver,
      ApplicationEventPublisher events,
      TransactionTemplate transaction,
      Clock clock) {
    this.searchRepository = searchRepository;
    this.versionRepository = versionRepository;
    this.finder = finder;
    this.rateLimiter = rateLimiter;
    this.autoPayment = autoPayment;
    this.cities = cities;
    this.resolver = resolver;
    this.events = events;
    this.transaction = transaction;
    this.clock = clock;
  }

  /**
   * 검색을 저장하고 바로 돌려준다. 한 사람이 동시에 하나만 돌릴 수 있다(먼저 확인하고, 동시에 두 요청이 와도 DB 부분 유니크 인덱스가 막는다). 하루 횟수를 넘으면
   * {@code SEARCH429_1}.
   *
   * <p>자동 결제를 켠 검색은 {@code askBack}을 보내도 되묻지 않는다. 답을 기다리는 동안 결제가 멈춰 있지 않게 한다.
   *
   * <p>자동 결제를 켜고 시작하는데 서명을 확인하지 못했거나 켤 수 없으면 검색도 시작하지 않는다({@link SearchAutoPayment}). 서명 확인과 보관은 외부
   * 호출이라 트랜잭션을 열기 전에 한다.
   */
  public SearchResDTO.Started start(Long userId, SearchReqDTO.Start request) {
    // 서명은 한 번만 쓸 수 있다. 시작하지 못할 것이 뻔하면 쓰기 전에 거절한다.
    requireNotSearching(userId);
    SearchSentences sentences =
        new SearchSentences(
            request.flightSentence(), request.staySentence(), request.experienceSentence());
    SearchAutoPayment.Approval approval =
        request.autoPayment() == null
            ? null
            : autoPayment.approve(userId, sentences, request.autoPayment());
    boolean askBack = Boolean.TRUE.equals(request.askBack()) && approval == null;
    return Objects.requireNonNull(
        transaction.execute(tx -> save(userId, sentences, askBack, approval)));
  }

  private void requireNotSearching(Long userId) {
    if (searching(userId)) {
      throw new GeneralException(SearchErrorCode.SEARCH_IN_PROGRESS);
    }
  }

  private SearchResDTO.Started save(
      Long userId,
      SearchSentences sentences,
      boolean askBack,
      SearchAutoPayment.@Nullable Approval approval) {
    requireNotSearching(userId);
    if (approval != null) {
      approval.requireAvailable();
    }
    rateLimiter.acquire(userId);

    Instant now = clock.instant();
    Search search = searchRepository.save(new Search(userId, now));
    SearchVersion version;
    try {
      version =
          versionRepository.saveAndFlush(
              new SearchVersion(
                  search.getId(),
                  userId,
                  FIRST_VERSION,
                  sentences.flight(),
                  sentences.stay(),
                  sentences.experience(),
                  askBack,
                  now));
    } catch (DataIntegrityViolationException e) {
      throw new GeneralException(SearchErrorCode.SEARCH_IN_PROGRESS, e);
    }
    Long autoPaymentId =
        approval == null ? null : approval.reserve(search.getId(), version.getVersionNo());
    events.publishEvent(new SearchStartedEvent(version.getId(), null));
    return new SearchResDTO.Started(
        search.getId(),
        version.getVersionNo(),
        version.getStatus().name(),
        version.getProgressStep().name(),
        version.getStartedAt(),
        autoPaymentId);
  }

  /**
   * 수정 요청으로 새 버전을 만들고 바로 돌려준다. 최신 버전의 문장 3개를 그대로 옮기고 수정 요청만 붙인다. 최신 버전이 실패·취소였어도 받는다(결과 비교는 앞의 끝난
   * 버전과 한다). 진행 중인 검색이 있으면 {@code SEARCH409_1}, 하루 횟수를 넘으면 {@code SEARCH429_1}.
   *
   * <p>최신 버전이 답을 기다리고 있었으면 취소한다. 새 버전이 그 질문을 대신한다.
   *
   * <p>이 검색의 자동 결제가 기다리고 있었으면 멈춘다({@link SearchChangedEvent}).
   */
  @Transactional
  public SearchResDTO.Started revise(Long userId, Long searchId, SearchReqDTO.Revise request) {
    Search search = finder.search(userId, searchId);
    if (searching(userId)) {
      throw new GeneralException(SearchErrorCode.SEARCH_IN_PROGRESS);
    }
    rateLimiter.acquire(userId);

    Instant now = clock.instant();
    SearchVersion latest =
        versionRepository
            .findBySearchIdAndVersionNoForUpdate(searchId, search.getLatestVersionNo())
            .orElseThrow(() -> new GeneralException(SearchErrorCode.VERSION_NOT_FOUND));
    if (latest.needsInput()) {
      latest.cancel(now);
    }
    int next = search.nextVersion(now);
    SearchVersion version;
    try {
      version =
          versionRepository.saveAndFlush(
              SearchVersion.revision(latest, next, request.revisionRequest().strip(), now));
    } catch (DataIntegrityViolationException e) {
      throw new GeneralException(SearchErrorCode.SEARCH_IN_PROGRESS, e);
    }
    events.publishEvent(new SearchChangedEvent(searchId, SearchChangedEvent.Change.REVISION));
    events.publishEvent(new SearchStartedEvent(version.getId(), null));
    return new SearchResDTO.Started(
        searchId,
        version.getVersionNo(),
        version.getStatus().name(),
        version.getProgressStep().name(),
        version.getStartedAt(),
        null);
  }

  /**
   * 되묻기 질문의 답을 받아 같은 버전의 검색을 이어 간다. 해석해 둔 조건에 답을 합치므로 문장을 다시 해석하지 않고, 하루 횟수도 세지 않는다.
   *
   * <p>답을 합쳐도 검색할 수 없으면 그 이유({@code SEARCH422_*})로 거절하고 계속 답을 기다린다.
   */
  @Transactional
  public SearchResDTO.Started answer(
      Long userId, Long searchId, int versionNo, SearchReqDTO.Answer request) {
    SearchVersion version = finder.versionForUpdate(userId, searchId, versionNo).version();
    if (!version.needsInput()) {
      throw new GeneralException(SearchErrorCode.ANSWER_NOT_NEEDED);
    }
    Instant now = clock.instant();
    if (UnansweredSearchExpirer.expired(version.getAskedAt(), now)) {
      throw new GeneralException(SearchErrorCode.ANSWER_EXPIRED);
    }
    if (searching(userId)) {
      throw new GeneralException(SearchErrorCode.SEARCH_IN_PROGRESS);
    }

    CityCatalog.City city =
        request.destinationCityCode() == null
            ? null
            : cities
                .byCode(request.destinationCityCode())
                .orElseThrow(() -> new GeneralException(SearchErrorCode.UNSUPPORTED_DESTINATION));
    AgentClientResDTO.Requirements requirements =
        SearchAnswers.merge(
            PendingInputJson.requirements(version.getPendingRequirements()), city, request);
    resolver.resolve(requirements, null, LocalDate.ofInstant(now, SEOUL));

    version.resume(PendingInputJson.write(requirements), SearchAnswers.text(city, request));
    try {
      versionRepository.saveAndFlush(version);
    } catch (DataIntegrityViolationException e) {
      throw new GeneralException(SearchErrorCode.SEARCH_IN_PROGRESS, e);
    }
    events.publishEvent(new SearchStartedEvent(version.getId(), null));
    return new SearchResDTO.Started(
        searchId,
        version.getVersionNo(),
        version.getStatus().name(),
        version.getProgressStep().name(),
        version.getStartedAt(),
        null);
  }

  /** 진행 중이거나 답을 기다리는 검색을 멈춘다. 이미 끝났으면 {@code SEARCH409_2}. 뒤에서 돌던 검색은 다음 단계 저장에서 멈춘다. */
  @Transactional
  public SearchResDTO.Canceled cancel(Long userId, Long searchId, int versionNo) {
    SearchVersion version = finder.versionForUpdate(userId, searchId, versionNo).version();
    if (version.getStatus().isFinished()) {
      throw new GeneralException(SearchErrorCode.SEARCH_ALREADY_FINISHED);
    }
    version.cancel(clock.instant());
    events.publishEvent(new SearchFinishedEvent(searchId, versionNo, version.getStatus()));
    return new SearchResDTO.Canceled(searchId, versionNo, version.getStatus().name());
  }

  /** 사용자가 직접 시작한 검색이 돌고 있는가. 조건부 자동 결제가 뒤에서 하는 검색은 세지 않는다. */
  private boolean searching(Long userId) {
    return versionRepository.existsByUserIdAndStatusAndOrigin(
        userId, SearchStatus.IN_PROGRESS, SearchOrigin.USER);
  }
}
