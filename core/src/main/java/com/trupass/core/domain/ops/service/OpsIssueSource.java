package com.trupass.core.domain.ops.service;

import java.util.List;

/** 확인이 필요한 일을 아는 도메인이 구현한다. ops는 다른 도메인을 모른다. */
public interface OpsIssueSource {

  /** 한 번에 주는 최대 수. */
  int LIMIT = 50;

  /** 지금 열려 있는 일을 최근 것부터 {@link #LIMIT}개까지. 이미 알린 일도 넣는다. */
  List<OpsIssue> open();
}
