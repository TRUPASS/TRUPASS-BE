package com.trupass.core.domain.ops.client;

/** 운영 알림을 보내지 못했다. 웹훅 주소는 그 자체가 비밀이라, 원인 예외(주소가 들어 있다)를 담지 않는다. */
public class OpsAlertException extends RuntimeException {
  public OpsAlertException(String reason) {
    super(reason);
  }
}
