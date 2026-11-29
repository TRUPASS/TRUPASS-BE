package com.trupass.core.domain.search.entity;

import com.trupass.core.domain.search.entity.enums.ConditionCategory;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** 검색 결과 화면에 보여 줄 적용 조건 한 줄(예: 출발지 · 서울(ICN)). */
@Entity
@Table(name = "search_conditions")
public class SearchCondition {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "search_version_id", nullable = false)
  private Long searchVersionId;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 16)
  private ConditionCategory category;

  @Column(nullable = false, length = 50)
  private String label;

  @Column(name = "condition_value", nullable = false, length = 200)
  private String value;

  /** 조건을 어떻게 정했는지 덧붙이는 말(예: 말하지 않아서 기본값으로 정함). */
  @Column(length = 500)
  private String note;

  /** 이전 버전과 비교해 바뀐 조건인지. 첫 버전은 모두 false. */
  @Column(nullable = false)
  private boolean changed;

  @Column(name = "sort_order", nullable = false)
  private int sortOrder;

  protected SearchCondition() {}

  public SearchCondition(
      Long searchVersionId,
      ConditionCategory category,
      String label,
      String value,
      String note,
      boolean changed,
      int sortOrder) {
    this.searchVersionId = searchVersionId;
    this.category = category;
    this.label = label;
    this.value = value;
    this.note = note;
    this.changed = changed;
    this.sortOrder = sortOrder;
  }

  public Long getId() {
    return id;
  }

  public Long getSearchVersionId() {
    return searchVersionId;
  }

  public ConditionCategory getCategory() {
    return category;
  }

  public String getLabel() {
    return label;
  }

  public String getValue() {
    return value;
  }

  public String getNote() {
    return note;
  }

  public boolean isChanged() {
    return changed;
  }

  public int getSortOrder() {
    return sortOrder;
  }

  /** 앞 버전과 값이 달라 결과 화면 요청 표에서 표시할 줄이다. */
  public void markChanged() {
    this.changed = true;
  }

  /** 검색 중에 조건이 넓어졌을 때(예: 출발일을 앞뒤로 넓힘) 값과 설명을 바꾼다. */
  public void update(String value, String note) {
    this.value = value;
    this.note = note;
  }
}
