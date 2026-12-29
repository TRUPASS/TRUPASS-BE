package com.trupass.core.domain.autopayment.service;

import com.trupass.core.domain.search.service.SearchSentences;
import java.util.List;

/**
 * 검색하면서 켜는 자동 결제의 조건. 이 전체에 서명한다.
 *
 * @param travelerIds 탑승객 · 투숙객으로 넣을 여행자
 * @param maxAmount 확정 금액이 이보다 비싸면 결제하지 않는다. 서명을 준비할 때 결제 권한의 1회 한도다
 * @param waitMinutes 안내 메일을 보낸 뒤 결제하기까지 기다리는 시간(분)
 */
record AutoPaymentTerms(
    SearchSentences sentences,
    List<Long> travelerIds,
    long maxAmount,
    String currency,
    int waitMinutes) {}
