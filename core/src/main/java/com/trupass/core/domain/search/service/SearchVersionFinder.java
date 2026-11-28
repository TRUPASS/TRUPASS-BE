package com.trupass.core.domain.search.service;

import com.trupass.core.domain.search.entity.Search;
import com.trupass.core.domain.search.entity.SearchVersion;
import com.trupass.core.domain.search.exception.SearchErrorCode;
import com.trupass.core.domain.search.repository.SearchRepository;
import com.trupass.core.domain.search.repository.SearchVersionRepository;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import org.springframework.stereotype.Component;

/**
 * 내 검색·버전만 찾는다. 남의 검색은 없는 검색과 똑같이 {@code SEARCH404_1}로 답한다(있는지조차 알려 주지 않는다).
 *
 * <p>호출하는 쪽 트랜잭션 안에서 쓴다.
 */
@Component
class SearchVersionFinder {
  private final SearchRepository searchRepository;
  private final SearchVersionRepository versionRepository;

  SearchVersionFinder(
      SearchRepository searchRepository, SearchVersionRepository versionRepository) {
    this.searchRepository = searchRepository;
    this.versionRepository = versionRepository;
  }

  record Owned(Search search, SearchVersion version) {}

  Search search(Long userId, Long searchId) {
    return searchRepository
        .findByIdAndUserId(searchId, userId)
        .orElseThrow(() -> new GeneralException(SearchErrorCode.SEARCH_NOT_FOUND));
  }

  Owned version(Long userId, Long searchId, int versionNo) {
    Search search = search(userId, searchId);
    SearchVersion version =
        versionRepository
            .findBySearchIdAndVersionNo(searchId, versionNo)
            .orElseThrow(() -> new GeneralException(SearchErrorCode.VERSION_NOT_FOUND));
    return new Owned(search, version);
  }

  /** 잠그고 읽는다(취소용). 이 트랜잭션에서 버전을 처음 읽을 때만 쓴다. */
  Owned versionForUpdate(Long userId, Long searchId, int versionNo) {
    Search search = search(userId, searchId);
    SearchVersion version =
        versionRepository
            .findBySearchIdAndVersionNoForUpdate(searchId, versionNo)
            .orElseThrow(() -> new GeneralException(SearchErrorCode.VERSION_NOT_FOUND));
    return new Owned(search, version);
  }
}
