package com.trupass.core.domain.ops.service;

import java.time.Instant;

/**
 * 운영자가 확인해야 하는 일. 팀이 쓰는 메신저로 나가므로 이름 · 이메일 · 카드 정보를 넣지 않는다.
 *
 * @param level 얼마나 급한가. 급한 것부터 적는다
 * @param key 같은 일이면 같은 값. 한 번 알린 key는 다시 알리지 않는다
 * @param text 한 줄 설명
 */
public record OpsIssue(Level level, String key, String text) {

  /** 급한 순서대로 적는다. */
  public enum Level {
    /** 돈이 맞지 않거나 맞지 않을 수 있다. */
    MONEY,
    /** 데이터를 잃을 수 있다. */
    DATA,
    /** 돈과 데이터는 그대로다. 많으면 글에 하나하나 적지 않고 수만 센다. */
    MINOR
  }

  /**
   * @param kind 일의 종류(영문)
   * @param targetId 대상 번호
   * @param since 생긴 때. 풀렸다가 다시 생기면 달라져 다시 알린다
   */
  public static OpsIssue of(Level level, String kind, Long targetId, Instant since, String text) {
    return new OpsIssue(level, kind + ":" + targetId + ":" + since.toEpochMilli(), text);
  }
}
