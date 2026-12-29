package com.trupass.core.domain.search.service;

import com.trupass.core.domain.search.dto.SearchReqDTO;
import com.trupass.core.global.apiPayload.exception.GeneralException;

/** 검색을 시작하며 자동 결제를 켠다. 구현은 자동 결제 도메인에 있다. 검색은 자동 결제가 무엇을 확인하고 저장하는지 모른다. */
public interface SearchAutoPayment {

  /**
   * 사용자가 이 검색 문장으로 자동 결제를 켜는 데 서명했는지 확인하고, 서명 원본을 보관한다. 외부 호출이 있어 검색을 시작하는 트랜잭션 밖에서 부른다. 서명 하나로 한
   * 번만 부를 수 있다.
   *
   * @param sentences 시작할 검색의 문장. 서명한 문장과 같아야 한다
   * @throws GeneralException 서명을 확인하지 못했거나 켤 수 없는 까닭
   */
  Approval approve(Long userId, SearchSentences sentences, SearchReqDTO.AutoPayment request);

  /** 자동 결제를 켜고 시작한 검색인지. 그사이 멈췄어도 true다. 검색을 시작하는 트랜잭션 밖에서 부른다. */
  boolean reserved(Long searchId, int versionNo);

  /** 확인한 서명. 검색을 시작하는 트랜잭션 안에서 쓴다. 던지면 검색도 시작하지 않는다. */
  interface Approval {

    /**
     * 지금 켤 수 있는지 본다. 하루 검색 횟수를 쓰기 전에 부른다.
     *
     * @throws GeneralException 켤 수 없는 까닭
     */
    void requireAvailable();

    /** 방금 저장한 검색에 자동 결제를 붙인다. 자동 결제 번호를 돌려준다. */
    Long reserve(Long searchId, int versionNo);
  }
}
