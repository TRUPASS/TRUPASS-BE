package com.trupass.core.domain.ops.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import org.hibernate.annotations.Immutable;

/** 운영자에게 알린 일(V35). 새 행은 {@code OpsAlertRepository#markSent}로만 넣는다. */
@Entity
@Immutable
@Table(name = "ops_alerts")
public class OpsAlert {

  @Id
  @Column(name = "issue_key", length = 100)
  private String issueKey;

  @Column(name = "sent_at", nullable = false)
  private Instant sentAt;

  protected OpsAlert() {}
}
