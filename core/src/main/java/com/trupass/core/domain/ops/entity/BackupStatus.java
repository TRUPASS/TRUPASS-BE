package com.trupass.core.domain.ops.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import org.hibernate.annotations.Immutable;
import org.jspecify.annotations.Nullable;

/** 하루 백업의 상태(V38). 서버의 db-backup 컨테이너({@code infra/backup/pg-backup.sh})가 적는다. core는 읽기만 한다. */
@Entity
@Immutable
@Table(name = "backup_status")
public class BackupStatus {

  @Id
  @Column(name = "name", length = 40)
  private String name;

  @Column(name = "last_success_at")
  private @Nullable Instant lastSuccessAt;

  @Column(name = "checked_at", nullable = false)
  private Instant checkedAt;

  protected BackupStatus() {}

  public String getName() {
    return name;
  }

  /** 남아 있는 가장 최근 백업의 시각. 하나도 없으면 null. */
  public @Nullable Instant getLastSuccessAt() {
    return lastSuccessAt;
  }

  /** 백업 컨테이너가 마지막으로 적은 시각. */
  public Instant getCheckedAt() {
    return checkedAt;
  }
}
