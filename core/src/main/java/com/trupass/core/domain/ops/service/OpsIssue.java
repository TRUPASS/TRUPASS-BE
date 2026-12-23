package com.trupass.core.domain.ops.service;

import java.time.Instant;

/**
 * 운영자가 확인해야 하는 일. 팀이 쓰는 메신저로 나가므로 이름 · 이메일 · 카드 정보를 넣지 않는다.
 *
 * @param key 같은 일이면 같은 값. 한 번 알린 key는 다시 알리지 않는다
 * @param text 한 줄 설명
 */
public record OpsIssue(String key, String text) {

  /**
   * @param kind 일의 종류(영문)
   * @param targetId 대상 번호
   * @param since 생긴 때. 풀렸다가 다시 생기면 달라져 다시 알린다
   */
  public static OpsIssue of(String kind, Long targetId, Instant since, String text) {
    return new OpsIssue(kind + ":" + targetId + ":" + since.toEpochMilli(), text);
  }
}
