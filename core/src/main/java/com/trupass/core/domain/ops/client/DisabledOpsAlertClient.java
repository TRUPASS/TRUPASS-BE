package com.trupass.core.domain.ops.client;

/** 보낼 곳을 설정하지 않았다. */
public class DisabledOpsAlertClient implements OpsAlertClient {

  @Override
  public boolean enabled() {
    return false;
  }

  @Override
  public void send(String text) {
    throw new OpsAlertException("disabled");
  }
}
