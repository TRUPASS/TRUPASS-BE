package com.trupass.core.domain.search.client.paid;

import com.trupass.core.domain.search.client.StaySearchClient;
import com.trupass.core.domain.search.client.dto.SearchClientReqDTO;
import com.trupass.core.domain.search.client.dto.SearchClientResDTO;
import com.trupass.core.domain.search.repository.SearchProviderCallRepository;
import java.util.List;
import java.util.function.BooleanSupplier;
import tools.jackson.core.type.TypeReference;

/** 유료 숙소 공급사를 캐시·한도로 감싼다. 요청한 날짜가 아니면 캐시만 본다. */
public final class PaidStaySearchClient implements StaySearchClient {
  private final StaySearchClient delegate;
  private final PaidCallGate<SearchClientResDTO.StayOffer> gate;

  /**
   * @param delegate 실제로 공급사를 부르는 client.
   * @param available 공급사를 지금 부를 수 있는지. false면 한도를 잡지 않고 캐시만 본다.
   */
  public PaidStaySearchClient(
      StaySearchClient delegate,
      SearchProviderCallRepository repository,
      SearchProviderCallRepository.Policy policy,
      BooleanSupplier available) {
    this.delegate = delegate;
    this.gate =
        new PaidCallGate<>(
            repository,
            policy,
            new TypeReference<List<SearchClientResDTO.StayOffer>>() {},
            (o, t) ->
                o.withFetchedAt(
                    o.fetchedAt() != null && o.fetchedAt().isBefore(t) ? o.fetchedAt() : t),
            available);
  }

  @Override
  public List<SearchClientResDTO.StayOffer> search(SearchClientReqDTO.Stay request) {
    return gate.search(
        canonical(request),
        request.requestedDates(),
        request.freshSince(),
        () -> delegate.search(request));
  }

  @Override
  public List<String> providerNames() {
    return delegate.providerNames();
  }

  /** 캐시 키에 쓰는 조건 문자열. 요청한 날짜인지는 넣지 않아서 넓힌 날짜 조회도 같은 응답을 찾는다. */
  static String canonical(SearchClientReqDTO.Stay r) {
    return String.join(
        "|",
        "S",
        r.cityName(),
        r.countryCode(),
        String.valueOf(r.checkin()),
        String.valueOf(r.checkout()),
        String.valueOf(r.adults()),
        String.valueOf(r.minReviewScore()),
        String.valueOf(r.limit()));
  }
}
