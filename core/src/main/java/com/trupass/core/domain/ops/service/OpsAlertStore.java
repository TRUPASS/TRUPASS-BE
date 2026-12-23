package com.trupass.core.domain.ops.service;

import com.trupass.core.domain.ops.repository.OpsAlertRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** 알린 일의 기록. 짧은 트랜잭션만 연다. */
@Component
class OpsAlertStore {
  private final OpsAlertRepository repository;
  private final Clock clock;

  OpsAlertStore(OpsAlertRepository repository, Clock clock) {
    this.repository = repository;
    this.clock = clock;
  }

  /** 아직 알리지 않은 일. */
  @Transactional(readOnly = true)
  public List<OpsIssue> unsent(List<OpsIssue> issues) {
    if (issues.isEmpty()) {
      return List.of();
    }
    Set<String> sent = repository.findSent(issues.stream().map(OpsIssue::key).toList());
    return issues.stream().filter(issue -> !sent.contains(issue.key())).toList();
  }

  @Transactional
  public void sent(List<OpsIssue> issues) {
    Instant now = clock.instant();
    issues.forEach(issue -> repository.markSent(issue.key(), now));
  }
}
