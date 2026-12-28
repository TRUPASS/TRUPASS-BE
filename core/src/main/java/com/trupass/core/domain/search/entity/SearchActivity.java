package com.trupass.core.domain.search.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/** 검색하는 동안 한 일 하나. 저장은 {@code SearchActivityRepository.insertIfInProgress}로만 한다. */
@Entity
@Table(name = "search_activities")
public class SearchActivity {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "search_version_id", nullable = false)
  private Long searchVersionId;

  /** 화면에 그대로 보여 줄 문장. */
  @Column(nullable = false, length = 200)
  private String text;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  protected SearchActivity() {}

  public String getText() {
    return text;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }
}
