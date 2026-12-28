package com.trupass.core.domain.search.service;

import com.trupass.core.domain.search.dto.SearchReqDTO;
import com.trupass.core.global.apiPayload.exception.GeneralException;

/**
 * 검색을 시작하며 자동 결제를 켠다. 구현은 자동 결제 도메인에 있다. 검색은 자동 결제가 무엇을 확인하고 저장하는지 모른다.
 *
 * <p>{@link #requireAvailable}과 {@link #reserve}는 검색을 시작하는 트랜잭션 안에서 부른다. 던지면 검색도 시작하지 않는다.
 */
public interface SearchAutoPayment {

  /**
   * 지금 켤 수 있는지 본다. 하루 검색 횟수를 쓰기 전에 부른다.
   *
   * @throws GeneralException 켤 수 없는 까닭
   */
  void requireAvailable(Long userId, SearchReqDTO.AutoPayment request);

  /** 방금 저장한 검색에 자동 결제를 붙인다. 자동 결제 번호를 돌려준다. */
  Long reserve(Long userId, Long searchId, int versionNo, SearchReqDTO.AutoPayment request);

  /** 자동 결제를 켜고 시작한 검색인지. 그사이 멈췄어도 true다. 검색을 시작하는 트랜잭션 밖에서 부른다. */
  boolean reserved(Long searchId, int versionNo);
}
