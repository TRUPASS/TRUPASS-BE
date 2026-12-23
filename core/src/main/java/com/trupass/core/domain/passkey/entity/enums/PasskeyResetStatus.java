package com.trupass.core.domain.passkey.entity.enums;

/** 패스키 초기화 요청의 상태. 기다리는 중인지 초기화할 수 있는지는 시각으로 가린다. */
public enum PasskeyResetStatus {
  REQUESTED,
  COMPLETED,
  CANCELLED
}
