package com.trupass.core.domain.search.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.trupass.core.domain.search.client.StayGeocodeClient;
import com.trupass.core.domain.search.client.dto.SearchClientResDTO;
import com.trupass.core.domain.search.dto.SearchResDTO;
import com.trupass.core.domain.search.exception.SearchErrorCode;
import com.trupass.core.domain.search.repository.SearchStayOfferRepository;
import com.trupass.core.domain.search.service.SelectedStayFinder.SelectedStay;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.config.TrupassProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 좌표가 없는 숙소의 위치 찾기. 외부 호출과 저장소는 가짜다. */
class StayGeocoderTest {
  private static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");
  private static final Duration MISS_TTL = Duration.ofHours(1);
  private static final SearchClientResDTO.StayLocation FOUND =
      new SearchClientResDTO.StayLocation(16.0544, 108.2022, "베트남 다낭 하이쩌우", "Da Nang Bay Hotel");

  private final StayGeocodeClient client = mock(StayGeocodeClient.class);
  private final SearchStayOfferRepository repository = mock(SearchStayOfferRepository.class);
  private final MutableClock clock = new MutableClock(NOW);
  private StayGeocoder geocoder;

  @BeforeEach
  void setUp() {
    TrupassProperties properties = mock(TrupassProperties.class, RETURNS_DEEP_STUBS);
    given(properties.search().googlePlaces().missTtl()).willReturn(MISS_TTL);
    given(client.enabled()).willReturn(true);
    geocoder = new StayGeocoder(client, repository, new CityCatalog(), clock, properties);
  }

  @Test
  void 검색어는_호텔_이름과_도시_영문명이다() {
    assertThat(geocoder.query(" Da Nang Bay Hotel ", "DAD")).isEqualTo("Da Nang Bay Hotel");
    assertThat(geocoder.query("Hotel Gracery Shinjuku", "TYO"))
        .isEqualTo("Hotel Gracery Shinjuku Tokyo");
    assertThat(geocoder.query("Cross Hotel", "OSA")).isEqualTo("Cross Hotel Osaka");
    // 모르는 도시면 이름만
    assertThat(geocoder.query("Cross Hotel", "ZZZ")).isEqualTo("Cross Hotel");
  }

  @Test
  void 찾은_위치를_숙소_행에_적고_고른_숙소에_채운다() {
    given(client.geocode("Hotel Han River Da Nang", "VN")).willReturn(Optional.of(FOUND));
    SelectedStay stay = stay(null, null, null);

    SelectedStay filled = geocoder.fill(stay);

    assertThat(filled.latitude()).isEqualTo(16.0544);
    assertThat(filled.longitude()).isEqualTo(108.2022);
    assertThat(filled.address()).isEqualTo("베트남 다낭 하이쩌우");
    assertThat(filled.stayOfferId()).isEqualTo(100L);
    assertThat(filled.hotelName()).isEqualTo("Hotel Han River");
    verify(repository).locate(100L, 16.0544, 108.2022, "베트남 다낭 하이쩌우");
  }

  @Test
  void 공급사가_준_주소는_그대로_둔다() {
    given(client.geocode(anyString(), any())).willReturn(Optional.of(FOUND));

    assertThat(geocoder.fill(stay(null, null, "공급사 주소")).address()).isEqualTo("공급사 주소");
  }

  @Test
  void 좌표가_있으면_부르지_않는다() {
    SelectedStay stay = stay(16.0, 108.0, null);

    assertThat(geocoder.fill(stay)).isSameAs(stay);
    verify(client, never()).geocode(anyString(), any());
  }

  @Test
  void 키가_없으면_부르지_않는다() {
    given(client.enabled()).willReturn(false);
    SelectedStay stay = stay(null, null, null);

    assertThat(geocoder.fill(stay)).isSameAs(stay);
    verify(client, never()).geocode(anyString(), any());
  }

  @Test
  void 못_찾은_숙소는_한동안_다시_부르지_않는다() {
    given(client.geocode(anyString(), any())).willReturn(Optional.empty());
    SelectedStay stay = stay(null, null, null);

    assertThat(geocoder.fill(stay)).isSameAs(stay);
    assertThat(geocoder.fill(stay)).isSameAs(stay);
    verify(client, times(1)).geocode(anyString(), any());
    verify(repository, never()).locate(anyLong(), anyDouble(), anyDouble(), any());

    clock.advance(MISS_TTL);
    geocoder.fill(stay);
    verify(client, times(2)).geocode(anyString(), any());
  }

  @Test
  void 외부_호출이_실패해도_예외를_던지지_않는다() {
    given(client.geocode(anyString(), any()))
        .willThrow(new GeneralException(SearchErrorCode.SEARCH_TIMEOUT));
    SelectedStay stay = stay(null, null, null);

    assertThat(geocoder.fill(stay)).isSameAs(stay);
    // 실패도 잠깐은 기억한다
    geocoder.fill(stay);
    verify(client, times(1)).geocode(anyString(), any());
  }

  @Test
  void 잠깐의_실패는_짧게만_기억하고_다시_찾는다() {
    given(client.geocode(anyString(), any()))
        .willThrow(new GeneralException(SearchErrorCode.SEARCH_TIMEOUT))
        .willReturn(Optional.of(FOUND));
    SelectedStay stay = stay(null, null, null);

    assertThat(geocoder.fill(stay)).isSameAs(stay);
    assertThat(StayGeocoder.FAILURE_TTL).isLessThan(MISS_TTL);
    clock.advance(StayGeocoder.FAILURE_TTL);

    assertThat(geocoder.fill(stay).latitude()).isEqualTo(16.0544);
    verify(client, times(2)).geocode(anyString(), any());
    verify(repository).locate(100L, 16.0544, 108.2022, "베트남 다낭 하이쩌우");
  }

  @Test
  void 목적지에서_먼_곳은_버리고_적지_않는다() {
    // 같은 이름의 호텔이 하노이에서 잡힌 경우
    given(client.geocode(anyString(), any()))
        .willReturn(
            Optional.of(
                new SearchClientResDTO.StayLocation(
                    21.0285, 105.8542, "베트남 하노이", "Hotel Han River")));
    SelectedStay stay = stay(null, null, null);

    assertThat(geocoder.fill(stay)).isSameAs(stay);
    verify(repository, never()).locate(anyLong(), anyDouble(), anyDouble(), any());
    // 못 찾은 것으로 기억한다
    geocoder.fill(stay);
    verify(client, times(1)).geocode(anyString(), any());
  }

  @Test
  void 도심_거리_기준() {
    CityCatalog.City danang = new CityCatalog().byCode("DAD").orElseThrow();
    CityCatalog.City tokyo = new CityCatalog().byCode("TYO").orElseThrow();

    // 호이안 구시가지(약 25km)
    assertThat(StayGeocoder.near(danang, 15.8801, 108.3380)).isTrue();
    // 후에(약 80km)
    assertThat(StayGeocoder.near(danang, 16.4637, 107.5909)).isFalse();
    // 나리타 공항(약 57km)
    assertThat(StayGeocoder.near(tokyo, 35.7720, 140.3929)).isTrue();
    // 오사카
    assertThat(StayGeocoder.near(tokyo, 34.6937, 135.5023)).isFalse();
  }

  @Test
  void 목적지가_지원_도시가_아니면_부르지_않는다() {
    SearchResDTO.Combination combination =
        combination(
            new SearchResDTO.CombinationStay(
                100L, "Hotel Han River", null, 2, false, null, null, null));

    assertThat(geocoder.fill(combination, "ZZZ")).isSameAs(combination);
    assertThat(geocoder.fill(combination, null)).isSameAs(combination);
    verify(client, never()).geocode(anyString(), any());
  }

  @Test
  void 목적지_나라_코드를_함께_보낸다() {
    given(client.geocode(anyString(), any())).willReturn(Optional.empty());

    geocoder.fill(stay(null, null, null));

    verify(client).geocode("Hotel Han River Da Nang", "VN");
  }

  @Test
  void 저장에_실패해도_이번_응답에는_쓴다() {
    given(client.geocode(anyString(), any())).willReturn(Optional.of(FOUND));
    willThrow(new IllegalStateException("db down"))
        .given(repository)
        .locate(anyLong(), anyDouble(), anyDouble(), any());

    assertThat(geocoder.fill(stay(null, null, null)).latitude()).isEqualTo(16.0544);
  }

  @Test
  void 긴_주소는_300자로_잘라_저장한다() {
    String longAddress = "가".repeat(350);
    given(client.geocode(anyString(), any()))
        .willReturn(
            Optional.of(new SearchClientResDTO.StayLocation(16.0544, 108.2022, longAddress, null)));

    assertThat(geocoder.fill(stay(null, null, null)).address()).hasSize(300);
    verify(repository).locate(100L, 16.0544, 108.2022, "가".repeat(300));
  }

  @Test
  void 조합의_숙소에도_좌표를_채운다() {
    given(client.geocode("Hotel Han River Da Nang", "VN")).willReturn(Optional.of(FOUND));
    SearchResDTO.Combination combination =
        combination(
            new SearchResDTO.CombinationStay(
                100L, "Hotel Han River", null, 2, false, null, null, null));

    SearchResDTO.Combination filled = geocoder.fill(combination, "DAD");

    assertThat(filled.stay())
        .isEqualTo(
            new SearchResDTO.CombinationStay(
                100L, "Hotel Han River", null, 2, false, 16.0544, 108.2022, "베트남 다낭 하이쩌우"));
    assertThat(filled.totalAmount()).isEqualTo(combination.totalAmount());
    assertThat(filled.combinationId()).isEqualTo(combination.combinationId());
  }

  @Test
  void 좌표가_있는_조합은_그대로_준다() {
    SearchResDTO.Combination combination =
        combination(
            new SearchResDTO.CombinationStay(
                100L, "Hotel Han River", "Double", 2, true, 16.0, 108.0, "주소"));

    assertThat(geocoder.fill(combination, "DAD")).isSameAs(combination);
    verify(client, never()).geocode(anyString(), any());
  }

  @Test
  void 조합_숙소의_좌표_칸() {
    SearchResDTO.CombinationStay stay =
        new SearchResDTO.CombinationStay(1L, "Hotel", null, 2, false, null, null, "공급사 주소");

    assertThat(stay.located()).isFalse();
    assertThat(
            new SearchResDTO.CombinationStay(1L, "Hotel", null, 2, false, 1.0, null, null)
                .located())
        .isFalse();
    SearchResDTO.CombinationStay located = stay.withLocation(16.0, 108.0, "찾은 주소");
    assertThat(located.located()).isTrue();
    assertThat(located.latitude()).isEqualTo(16.0);
    assertThat(located.longitude()).isEqualTo(108.0);
    // 공급사 주소가 있으면 그대로 둔다
    assertThat(located.address()).isEqualTo("공급사 주소");
    assertThat(
            new SearchResDTO.CombinationStay(1L, "Hotel", null, 2, false, null, null, " ")
                .withLocation(16.0, 108.0, "찾은 주소")
                .address())
        .isEqualTo("찾은 주소");
  }

  private static SelectedStay stay(Double latitude, Double longitude, String address) {
    return new SelectedStay(
        1L, 1, 10L, "DAD", "", 100L, "Hotel Han River", latitude, longitude, address);
  }

  private static SearchResDTO.Combination combination(SearchResDTO.CombinationStay stay) {
    return new SearchResDTO.Combination(
        5L, 1L, 1, null, stay, List.of(), 300_000, 200_000, 0, 500_000, null, null, "KRW", NOW,
        NOW);
  }

  /** 테스트에서 시간을 앞으로 돌리는 시계. */
  private static final class MutableClock extends Clock {
    private Instant now;

    MutableClock(Instant now) {
      this.now = now;
    }

    void advance(Duration duration) {
      now = now.plus(duration);
    }

    @Override
    public ZoneOffset getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }
  }
}
