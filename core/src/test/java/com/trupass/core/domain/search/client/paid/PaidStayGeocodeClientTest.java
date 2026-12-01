package com.trupass.core.domain.search.client.paid;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.trupass.core.domain.search.client.StayGeocodeClient;
import com.trupass.core.domain.search.client.dto.SearchClientResDTO;
import com.trupass.core.domain.search.exception.SearchErrorCode;
import com.trupass.core.domain.search.repository.SearchProviderCallRepository;
import com.trupass.core.domain.search.repository.SearchProviderCallRepository.CachedResponse;
import com.trupass.core.domain.search.repository.SearchProviderCallRepository.Policy;
import com.trupass.core.domain.search.repository.SearchProviderCallRepository.Usage;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 유료 위치 검색 감싸개의 캐시 키와 한도. 위치는 합성 데이터다. */
class PaidStayGeocodeClientTest {
  private static final Policy POLICY =
      new Policy(
          "google_places",
          Duration.ofDays(30),
          Integer.MAX_VALUE,
          1000,
          Integer.MAX_VALUE,
          Integer.MAX_VALUE);
  private static final SearchClientResDTO.StayLocation FOUND =
      new SearchClientResDTO.StayLocation(16.0544, 108.2022);

  private final Map<String, CachedResponse> store = new HashMap<>();
  private final StayGeocodeClient delegate = mock(StayGeocodeClient.class);
  private SearchProviderCallRepository repository;

  @BeforeEach
  void setUp() {
    repository = mock(SearchProviderCallRepository.class);
    willAnswer(inv -> Optional.ofNullable(store.get(inv.<String>getArgument(1))))
        .given(repository)
        .find(any(), anyString());
    willAnswer(
            inv -> {
              store.put(
                  inv.getArgument(1),
                  new CachedResponse(inv.getArgument(2), Instant.parse("2026-12-01T00:00:00Z")));
              return null;
            })
        .given(repository)
        .save(any(), anyString(), anyString());
    given(repository.reserve(any())).willReturn(Optional.of(new Usage(1, 1, 1, 1)));
    given(delegate.enabled()).willReturn(true);
  }

  @Test
  void 같은_검색어는_한_번만_부르고_저장한_위치를_쓴다() {
    given(delegate.geocode("Hotel Han River Da Nang", "VN")).willReturn(Optional.of(FOUND));
    PaidStayGeocodeClient client =
        new PaidStayGeocodeClient(delegate, repository, POLICY, () -> true);

    assertThat(client.geocode("Hotel Han River Da Nang", "VN")).contains(FOUND);
    // 공백 · 대소문자만 다르면 같은 검색어다
    assertThat(client.geocode("  hotel  han river DA NANG ", "vn")).contains(FOUND);
    verify(delegate, times(1)).geocode(anyString(), any());
    verify(repository, times(1)).reserve(POLICY);
    assertThat(store).containsOnlyKeys(PaidCallGate.requestKey("G|VN|hotel han river da nang"));
    // 캐시에는 좌표만 남는다(Google 약관: 이름·주소는 저장하지 않는다)
    assertThat(store.values().iterator().next().payload())
        .isEqualTo("[{\"latitude\":16.0544,\"longitude\":108.2022}]");
  }

  @Test
  void 공급사가_실패하면_캐시에_남기지_않고_다음에_다시_부른다() {
    given(delegate.geocode(anyString(), any()))
        .willThrow(new GeneralException(SearchErrorCode.STAY_SEARCH_FAILED))
        .willReturn(Optional.of(FOUND));
    PaidStayGeocodeClient client =
        new PaidStayGeocodeClient(delegate, repository, POLICY, () -> true);

    assertThatThrownBy(() -> client.geocode("Hotel Han River Da Nang", "VN"))
        .isInstanceOf(GeneralException.class);
    assertThat(store).isEmpty();
    assertThat(client.geocode("Hotel Han River Da Nang", "VN")).contains(FOUND);
    verify(delegate, times(2)).geocode(anyString(), any());
  }

  @Test
  void 못_찾은_결과도_저장해서_다시_부르지_않는다() {
    given(delegate.geocode(anyString(), any())).willReturn(Optional.empty());
    PaidStayGeocodeClient client =
        new PaidStayGeocodeClient(delegate, repository, POLICY, () -> true);

    assertThat(client.geocode("Hotel Nowhere", "JP")).isEmpty();
    assertThat(client.geocode("Hotel Nowhere", "JP")).isEmpty();
    verify(delegate, times(1)).geocode(anyString(), any());
  }

  @Test
  void 한도가_차서_부르지_못하면_못_찾은_것과_나누려고_SEARCH_BUSY를_던진다() {
    given(repository.reserve(any())).willReturn(Optional.empty());
    PaidStayGeocodeClient client =
        new PaidStayGeocodeClient(delegate, repository, POLICY, () -> true);

    assertThatThrownBy(() -> client.geocode("Hotel Han River Da Nang", "VN"))
        .isInstanceOfSatisfying(
            GeneralException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(SearchErrorCode.SEARCH_BUSY));
    verify(delegate, never()).geocode(any(), any());
    assertThat(store).isEmpty();
  }

  @Test
  void 저장소_조회가_실패하면_SEARCH_BUSY를_던진다() {
    given(repository.find(any(), anyString())).willThrow(new IllegalStateException("db down"));
    PaidStayGeocodeClient client =
        new PaidStayGeocodeClient(delegate, repository, POLICY, () -> true);

    assertThatThrownBy(() -> client.geocode("Hotel Han River Da Nang", "VN"))
        .isInstanceOfSatisfying(
            GeneralException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(SearchErrorCode.SEARCH_BUSY));
    verify(repository, never()).reserve(any());
    verify(delegate, never()).geocode(any(), any());
  }

  @Test
  void 공급사가_꺼져_있으면_SEARCH_BUSY를_던지고_저장한_결과는_그대로_쓴다() {
    given(delegate.geocode(anyString(), any())).willReturn(Optional.empty());
    new PaidStayGeocodeClient(delegate, repository, POLICY, () -> true)
        .geocode("Hotel Nowhere", "JP");
    PaidStayGeocodeClient off =
        new PaidStayGeocodeClient(delegate, repository, POLICY, () -> false);

    // 저장한 빈 결과는 못 찾은 것이다(예외 없이 빈 값)
    assertThat(off.geocode("Hotel Nowhere", "JP")).isEmpty();
    assertThatThrownBy(() -> off.geocode("Hotel Han River Da Nang", "VN"))
        .isInstanceOfSatisfying(
            GeneralException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(SearchErrorCode.SEARCH_BUSY));
    verify(repository, times(1)).reserve(any());
    verify(delegate, times(1)).geocode(anyString(), any());
  }

  @Test
  void 빈_검색어는_한도를_잡지_않는다() {
    PaidStayGeocodeClient client =
        new PaidStayGeocodeClient(delegate, repository, POLICY, () -> true);

    assertThat(client.geocode(" ", "VN")).isEmpty();
    assertThat(client.geocode(null, "VN")).isEmpty();
    verify(repository, never()).reserve(any());
    verify(delegate, never()).geocode(any(), any());
  }

  @Test
  void 켜짐_여부는_감싼_client를_따른다() {
    given(delegate.enabled()).willReturn(false);

    assertThat(new PaidStayGeocodeClient(delegate, repository, POLICY, () -> true).enabled())
        .isFalse();
  }

  @Test
  void 캐시_키는_나라_코드를_붙이고_공백을_줄이고_소문자로_맞춘다() {
    assertThat(PaidStayGeocodeClient.canonical("  Hotel\tGracery   Shinjuku Tokyo ", "jp"))
        .isEqualTo("G|JP|hotel gracery shinjuku tokyo");
    // 같은 이름도 나라가 다르면 다른 검색이다
    assertThat(PaidStayGeocodeClient.canonical("Hotel", null)).isEqualTo("G|-|hotel");
  }
}
