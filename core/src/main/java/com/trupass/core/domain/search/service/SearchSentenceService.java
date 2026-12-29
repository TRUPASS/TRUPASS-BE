package com.trupass.core.domain.search.service;

import com.trupass.core.domain.search.entity.SearchVersion;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 저장된 검색 문장을 읽는다. 자동 결제가 서명한 문장과 대조할 때 쓴다. */
@Service
public class SearchSentenceService {
  private final SearchVersionFinder finder;

  SearchSentenceService(SearchVersionFinder finder) {
    this.finder = finder;
  }

  /** 내 검색이 아니면 {@code SEARCH404_1}, 없는 버전이면 {@code SEARCH404_2}. */
  @Transactional(readOnly = true)
  public SearchSentences sentences(Long userId, Long searchId, int versionNo) {
    SearchVersion version = finder.version(userId, searchId, versionNo).version();
    return new SearchSentences(
        version.getFlightSentence(), version.getStaySentence(), version.getExperienceSentence());
  }
}
