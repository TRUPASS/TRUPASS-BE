package com.trupass.core.domain.search.service;

import com.trupass.core.domain.search.repository.SearchActivityRepository;
import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 검색하는 동안 한 일을 화면에 보여 줄 문장으로 남긴다. 문장은 core가 정한 틀로 만들고, AI가 쓴 글은 넣지 않는다.
 *
 * <p>과정은 덤이라 저장하지 못해도 예외를 던지지 않는다.
 */
@Component
public class SearchActivityLog {
  private static final Logger log = LoggerFactory.getLogger(SearchActivityLog.class);
  private static final int MAX_LENGTH = 200;

  private final SearchActivityRepository repository;
  private final Clock clock;

  public SearchActivityLog(SearchActivityRepository repository, Clock clock) {
    this.repository = repository;
    this.clock = clock;
  }

  void record(Long versionId, String text) {
    try {
      repository.insertIfInProgress(
          versionId, SearchStepWriter.truncate(text, MAX_LENGTH), clock.instant());
    } catch (RuntimeException e) {
      log.warn("search {} activity not recorded: {}", versionId, e.toString());
    }
  }
}
