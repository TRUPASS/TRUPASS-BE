package com.trupass.core.domain.search.client.paid;

import com.trupass.core.domain.search.client.StayGeocodeClient;
import com.trupass.core.domain.search.client.dto.SearchClientResDTO;
import com.trupass.core.domain.search.repository.SearchProviderCallRepository;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import tools.jackson.core.type.TypeReference;

/**
 * 유료 위치 검색을 캐시·한도로 감싼다. 같은 검색어는 저장한 결과(못 찾은 결과 포함)를 쓴다.
 *
 * <p>저장하는 것은 좌표(위도·경도)뿐이고 {@code cache-ttl}(기본 30일)이 지나면 버린다(지난 행은 저장할 때와 조회할 때 한 시간에 한 번 지운다).
 * Google 약관이 좌표만 30일까지 잠시 저장하도록 허용해서 이름·주소는 담지 않는다({@link SearchClientResDTO.StayLocation}).
 */
public final class PaidStayGeocodeClient implements StayGeocodeClient {
  private final StayGeocodeClient delegate;
  private final PaidCallGate<SearchClientResDTO.StayLocation> gate;

  /**
   * @param delegate 실제로 공급사를 부르는 client.
   * @param available 공급사를 지금 부를 수 있는지. false면 한도를 잡지 않고 캐시만 본다.
   */
  public PaidStayGeocodeClient(
      StayGeocodeClient delegate,
      SearchProviderCallRepository repository,
      SearchProviderCallRepository.Policy policy,
      BooleanSupplier available) {
    this.delegate = delegate;
    this.gate =
        new PaidCallGate<>(
            repository,
            policy,
            new TypeReference<List<SearchClientResDTO.StayLocation>>() {},
            (location, at) -> location,
            available);
  }

  @Override
  public boolean enabled() {
    return delegate.enabled();
  }

  @Override
  public Optional<SearchClientResDTO.StayLocation> geocode(String query, String regionCode) {
    if (query == null || query.isBlank()) {
      return Optional.empty();
    }
    List<SearchClientResDTO.StayLocation> found =
        gate.search(
            canonical(query, regionCode),
            true,
            () -> delegate.geocode(query, regionCode).map(List::of).orElse(List.of()));
    return found.isEmpty() ? Optional.empty() : Optional.of(found.getFirst());
  }

  /** 캐시 키에 쓰는 검색어. 나라 코드를 앞에 붙이고, 공백을 하나로 줄이고 소문자로 맞춘다. */
  static String canonical(String query, String regionCode) {
    String region =
        regionCode == null || regionCode.isBlank()
            ? "-"
            : regionCode.strip().toUpperCase(Locale.ROOT);
    return "G|" + region + "|" + query.strip().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
  }
}
