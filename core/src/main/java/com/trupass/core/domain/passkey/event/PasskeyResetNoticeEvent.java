package com.trupass.core.domain.passkey.event;

/** 패스키 초기화를 요청했거나 끝냈다. 요청 · 완료를 적는 트랜잭션 안에서 발행한다. */
public record PasskeyResetNoticeEvent(Long userId, Stage stage) {

  public enum Stage {
    REQUESTED,
    COMPLETED
  }
}
