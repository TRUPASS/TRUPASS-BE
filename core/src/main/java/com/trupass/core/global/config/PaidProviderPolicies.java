package com.trupass.core.global.config;

import com.trupass.core.domain.search.repository.SearchProviderCallRepository.Policy;
import java.util.List;
import java.util.Set;

/**
 * 유료 공급사(Ignav, SerpApi, Google Places)의 캐시 유효기간과 한도. {@link ClientConfig}가 client를 감쌀 때와 지난 캐시 행을
 * 지우는 주기 작업이 같은 값을 쓴다.
 */
public final class PaidProviderPolicies {
  private static final String GOOGLE_PLACES = "google_places";

  /** 정리 작업이 다음 실행 전에 만료될 행까지 미리 지우는 공급사. Google 약관상 좌표를 30일 넘겨 두면 안 된다. 나머지 공급사는 이미 만료된 행만 지운다. */
  public static final Set<String> PURGE_AHEAD = Set.of(GOOGLE_PLACES);

  private PaidProviderPolicies() {}

  static Policy ignav(TrupassProperties.Ignav ignav) {
    return new Policy(
        "ignav",
        ignav.cacheTtl(),
        ignav.totalLimit(),
        Integer.MAX_VALUE,
        ignav.dailyLimit(),
        Integer.MAX_VALUE);
  }

  static Policy serpApi(TrupassProperties.SerpApi serp) {
    return new Policy(
        "serpapi",
        serp.cacheTtl(),
        Integer.MAX_VALUE,
        serp.monthlyLimit(),
        serp.dailyLimit(),
        serp.hourlyLimit());
  }

  static Policy googlePlaces(TrupassProperties.GooglePlaces places) {
    return new Policy(
        GOOGLE_PLACES,
        places.cacheTtl(),
        Integer.MAX_VALUE,
        places.monthlyLimit(),
        Integer.MAX_VALUE,
        Integer.MAX_VALUE);
  }

  /** 모든 유료 공급사. 꺼 둔 공급사도 넣는다(끄기 전에 저장한 행도 유효기간 뒤에 지워야 한다). */
  public static List<Policy> all(TrupassProperties properties) {
    TrupassProperties.Search search = properties.search();
    return List.of(
        ignav(search.ignav()), serpApi(search.serpapi()), googlePlaces(search.googlePlaces()));
  }
}
