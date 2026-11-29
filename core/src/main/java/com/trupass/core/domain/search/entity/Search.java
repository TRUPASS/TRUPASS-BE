package com.trupass.core.domain.search.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/** 검색 한 건. 문장을 고쳐 다시 찾으면 같은 검색 아래 버전이 늘어난다(재검색은 아직 없다). */
@Entity
@Table(name = "searches")
public class Search {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "user_id", nullable = false)
  private Long userId;

  @Column(name = "latest_version_no", nullable = false)
  private int latestVersionNo;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt;

  protected Search() {}

  public Search(Long userId, Instant now) {
    this.userId = userId;
    this.latestVersionNo = 1;
    this.createdAt = now;
    this.updatedAt = now;
  }

  /** 수정 요청으로 다음 버전을 만든다. 새 버전 번호를 돌려준다. */
  public int nextVersion(Instant now) {
    this.latestVersionNo++;
    this.updatedAt = now;
    return latestVersionNo;
  }

  public Long getId() {
    return id;
  }

  public Long getUserId() {
    return userId;
  }

  public int getLatestVersionNo() {
    return latestVersionNo;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }

  public Instant getUpdatedAt() {
    return updatedAt;
  }
}
