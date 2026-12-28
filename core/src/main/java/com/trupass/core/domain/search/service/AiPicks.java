package com.trupass.core.domain.search.service;

import com.trupass.core.domain.search.dto.SearchResDTO;
import com.trupass.core.domain.search.entity.enums.AiPickStatus;
import java.util.List;

/**
 * AI가 고른 조합과 한 줄 요약.
 *
 * @param options {@code READY}일 때만 있다.
 * @param summary {@code READY}가 아니면 null.
 */
public record AiPicks(AiPickStatus status, List<SearchResDTO.Option> options, String summary) {
  static final AiPicks FAILED = new AiPicks(AiPickStatus.FAILED, List.of(), null);
  static final AiPicks NO_TASTE = new AiPicks(AiPickStatus.NO_TASTE, List.of(), null);

  static AiPicks ready(List<SearchResDTO.Option> options, String summary) {
    return new AiPicks(AiPickStatus.READY, options, summary);
  }
}
