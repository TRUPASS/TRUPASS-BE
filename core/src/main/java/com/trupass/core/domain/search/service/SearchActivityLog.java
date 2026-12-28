package com.trupass.core.domain.search.service;

import com.trupass.core.domain.search.entity.SearchActivity;
import com.trupass.core.domain.search.repository.SearchActivityRepository;
import java.time.Clock;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 검색하는 동안 한 일을 화면에 보여 줄 문장으로 남긴다. 문장은 core가 정한 틀로 만들고, AI가 쓴 글은 넣지 않는다.
 *
 * <p>과정은 덤이라 저장하거나 읽지 못해도 예외를 던지지 않는다.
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

  /** 오래된 것부터. 읽지 못하면 빈 목록이다. 실패가 다른 조회까지 되돌리지 않게 트랜잭션 밖에서 부른다. */
  List<SearchActivity> list(Long versionId) {
    try {
      return repository.findBySearchVersionIdOrderByIdAsc(versionId);
    } catch (RuntimeException e) {
      log.warn("search {} activities not read: {}", versionId, e.toString());
      return List.of();
    }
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
