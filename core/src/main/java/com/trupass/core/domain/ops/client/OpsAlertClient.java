package com.trupass.core.domain.ops.client;

/** 운영자에게 글을 보낸다. */
public interface OpsAlertClient {

  /** 보낼 곳이 설정돼 있는가. false면 {@link #send}를 부르지 않는다. */
  boolean enabled();

  /**
   * 보낸다.
   *
   * @throws OpsAlertException 받는 쪽이 받지 않았거나 닿지 못했을 때
   */
  void send(String text);
}
