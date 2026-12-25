package com.trupass.core.domain.search.service;

import com.trupass.core.domain.search.entity.SearchVersion;
import com.trupass.core.domain.search.entity.enums.SearchStatus;
import com.trupass.core.domain.search.event.SearchFinishedEvent;
import com.trupass.core.domain.search.exception.SearchErrorCode;
import com.trupass.core.domain.search.repository.SearchVersionRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 서버가 뜰 때, 전에 돌다가 서버가 꺼져 멈춘 검색을 FAILED({@code SEARCH500_2})로 바꾼다. 그대로 두면 진행 중으로 남아 그 사람이 새 검색을 시작할
 * 수 없다(한 사람당 진행 중 1개).
 *
 * <p>서버를 한 대만 띄운다고 가정한다. 두 대를 겹쳐 띄우는 배포(blue/green)에서는 새 서버가 옛 서버의 검색을 실패로 바꿀 수 있다.
 */
@Component
public class StaleSearchCleaner {
  private static final Logger log = LoggerFactory.getLogger(StaleSearchCleaner.class);

  private final SearchVersionRepository versionRepository;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  public StaleSearchCleaner(
      SearchVersionRepository versionRepository, ApplicationEventPublisher events, Clock clock) {
    this.versionRepository = versionRepository;
    this.events = events;
    this.clock = clock;
  }

  @EventListener(ApplicationReadyEvent.class)
  @Transactional
  public void failInterruptedSearches() {
    List<SearchVersion> stale = versionRepository.findByStatus(SearchStatus.IN_PROGRESS);
    if (stale.isEmpty()) {
      return;
    }
    Instant now = clock.instant();
    SearchErrorCode reason = SearchErrorCode.SEARCH_INTERRUPTED;
    for (SearchVersion v : stale) {
      v.fail(reason.getCode(), reason.getMessage(), now);
      events.publishEvent(
          new SearchFinishedEvent(v.getSearchId(), v.getVersionNo(), v.getStatus()));
    }
    log.warn("marked {} interrupted searches as FAILED", stale.size());
  }
}
