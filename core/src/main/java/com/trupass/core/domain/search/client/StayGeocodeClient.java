package com.trupass.core.domain.search.client;

import com.trupass.core.domain.search.client.dto.SearchClientResDTO;
import java.util.Optional;

/** 숙소 이름으로 위치(좌표만)를 찾는다. 좌표를 주지 않는 숙소 공급사(SerpApi 등)를 메운다. */
public interface StayGeocodeClient {

  /** 키가 있어서 부를 수 있는지. false면 {@link #geocode}를 부르지 않는다. */
  boolean enabled();

  /**
   * 검색어(예: {@code 호텔 이름 + 도시 영문명})에 가장 맞는 숙소 하나. 못 찾으면 빈 값이다.
   *
   * @param regionCode 목적지 나라 코드(ISO 3166-1 alpha-2). 모르면 null.
   * @throws com.trupass.core.global.apiPayload.exception.GeneralException 공급사 호출이 실패했거나, 저장소 실패·한도
   *     초과 등으로 부르지 못했을 때(못 찾은 것과 나눈다).
   */
  Optional<SearchClientResDTO.StayLocation> geocode(String query, String regionCode);
}
