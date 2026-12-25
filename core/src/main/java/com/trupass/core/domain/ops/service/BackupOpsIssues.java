package com.trupass.core.domain.ops.service;

import com.trupass.core.domain.ops.entity.BackupStatus;
import com.trupass.core.domain.ops.repository.BackupStatusRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** 하루 백업이 멈췄거나 계속 실패하는 것. 백업 컨테이너가 없는 곳(로컬)은 적힌 상태가 없어 알리지 않는다. */
@Component
class BackupOpsIssues implements OpsIssueSource {

  /** 하루 한 번 백업한다. 걸리는 시간과 다시 해 보는 간격(10분)만큼 여유를 둔다. */
  static final Duration TOO_OLD = Duration.ofHours(26);

  /** 컨테이너는 10분마다 적는다. */
  static final Duration STOPPED = Duration.ofHours(1);

  private static final DateTimeFormatter AT =
      DateTimeFormatter.ofPattern("M월 d일 HH:mm").withZone(ZoneId.of("Asia/Seoul"));

  private final BackupStatusRepository repository;
  private final Clock clock;

  BackupOpsIssues(BackupStatusRepository repository, Clock clock) {
    this.repository = repository;
    this.clock = clock;
  }

  @Override
  @Transactional(readOnly = true)
  public Stream<OpsIssue> open() {
    Instant now = clock.instant();
    List<OpsIssue> issues = new ArrayList<>();
    for (BackupStatus status : repository.findAll()) {
      Instant success = status.getLastSuccessAt();
      if (success == null || success.isBefore(now.minus(TOO_OLD))) {
        issues.add(
            issue(
                "backup-old",
                status,
                success,
                "DB 백업이 하루 넘게 성공하지 못함: 마지막 성공 " + (success == null ? "없음" : AT.format(success))));
      }
      if (status.getCheckedAt().isBefore(now.minus(STOPPED))) {
        issues.add(
            issue(
                "backup-stopped",
                status,
                status.getCheckedAt(),
                "DB 백업 컨테이너가 멈춤: 마지막 확인 " + AT.format(status.getCheckedAt())));
      }
    }
    return issues.stream();
  }

  /** 다시 성공하거나 다시 떴다가 멈추면 {@code since}가 달라져 다시 알린다. */
  private static OpsIssue issue(
      String kind, BackupStatus status, @Nullable Instant since, String text) {
    return new OpsIssue(
        OpsIssue.Level.DATA,
        kind + ":" + status.getName() + ":" + (since == null ? "none" : since.toEpochMilli()),
        text);
  }
}
