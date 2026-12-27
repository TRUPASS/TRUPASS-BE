package com.trupass.core.domain.search.service;

import com.trupass.core.domain.search.exception.SearchErrorCode;
import com.trupass.core.domain.search.repository.SearchVersionRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 질문하고 {@link #ANSWER_LIMIT} 동안 답이 없는 검색을 FAILED({@code SEARCH410_1})로 끝낸다. 자동 결제를 켠 검색은 되묻지 않으므로
 * 따로 알릴 곳이 없다.
 */
@Component
public class UnansweredSearchExpirer {
  private static final Logger log = LoggerFactory.getLogger(UnansweredSearchExpirer.class);

  static final Duration ANSWER_LIMIT = Duration.ofMinutes(30);

  private final SearchVersionRepository versionRepository;
  private final Clock clock;

  public UnansweredSearchExpirer(SearchVersionRepository versionRepository, Clock clock) {
    this.versionRepository = versionRepository;
    this.clock = clock;
  }

  /** 답할 수 있는 시간이 지났는지. */
  static boolean expired(Instant askedAt, Instant now) {
    return !askedAt.plus(ANSWER_LIMIT).isAfter(now);
  }

  @Scheduled(initialDelayString = "1m", fixedRateString = "1m")
  @Transactional
  public void expire() {
    Instant now = clock.instant();
    SearchErrorCode reason = SearchErrorCode.ANSWER_EXPIRED;
    int expired =
        versionRepository.failUnanswered(
            now.minus(ANSWER_LIMIT), reason.getCode(), reason.getMessage(), now);
    if (expired > 0) {
      log.info("marked {} unanswered searches as FAILED", expired);
    }
  }
}
