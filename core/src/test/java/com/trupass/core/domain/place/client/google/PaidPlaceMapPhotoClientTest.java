package com.trupass.core.domain.place.client.google;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.trupass.core.domain.place.client.PlaceMapPhotoClient;
import com.trupass.core.domain.place.client.dto.PlaceClientResDTO;
import com.trupass.core.domain.place.exception.PlaceErrorCode;
import com.trupass.core.domain.search.repository.SearchProviderCallRepository;
import com.trupass.core.domain.search.repository.SearchProviderCallRepository.CachedResponse;
import com.trupass.core.domain.search.repository.SearchProviderCallRepository.Policy;
import com.trupass.core.domain.search.repository.SearchProviderCallRepository.Usage;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

/** 장소 사진 감싸개의 장소 ID 캐시와 사진 주소(유료) 한도. 장소는 합성 데이터다. */
class PaidPlaceMapPhotoClientTest {
  private static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");
  private static final Policy ID_POLICY =
      new Policy(
          "google_place_ids",
          Duration.ofDays(30),
          Integer.MAX_VALUE,
          Integer.MAX_VALUE,
          Integer.MAX_VALUE,
          Integer.MAX_VALUE);
  private static final Policy PHOTO_POLICY =
      new Policy(
          "google_place_photos",
          Duration.ofDays(1),
          Integer.MAX_VALUE,
          900,
          Integer.MAX_VALUE,
          Integer.MAX_VALUE);
  private static final String NAME = "国立西洋美術館";
  private static final double LAT = 35.7154;
  private static final double LNG = 139.7758;
  private static final String PLACE_ID = "ChIJtest_Place-01";
  private static final String PHOTO_NAME = "places/" + PLACE_ID + "/photos/AbCd_ef-123";
  private static final String PHOTO_URI =
      "https://lh3.googleusercontent.com/place-photos/test=s480";

  private final Map<String, CachedResponse> store = new HashMap<>();
  private final PlaceMapPhotoClient delegate = mock(PlaceMapPhotoClient.class);
  private final AtomicBoolean available = new AtomicBoolean(true);
  private SearchProviderCallRepository repository;

  @BeforeEach
  void setUp() {
    repository = mock(SearchProviderCallRepository.class);
    willAnswer(inv -> Optional.ofNullable(store.get(inv.<String>getArgument(1))))
        .given(repository)
        .find(any(), anyString());
    willAnswer(
            inv -> {
              store.put(inv.getArgument(1), new CachedResponse(inv.getArgument(2), NOW));
              return null;
            })
        .given(repository)
        .save(any(), anyString(), anyString());
    given(repository.reserve(any())).willReturn(Optional.of(new Usage(1, 1, 1, 1)));
    given(delegate.enabled()).willReturn(true);
  }

  private PaidPlaceMapPhotoClient client() {
    return new PaidPlaceMapPhotoClient(
        delegate,
        repository,
        ID_POLICY,
        PHOTO_POLICY,
        available::get,
        Clock.fixed(NOW, ZoneOffset.UTC));
  }

  // ---- 장소 ID 캐시 ----

  @Test
  void 같은_장소의_ID는_한_번만_찾고_ID_문자열만_저장한다() {
    given(delegate.placeId(anyString(), anyDouble(), anyDouble()))
        .willReturn(Optional.of(PLACE_ID));
    PaidPlaceMapPhotoClient client = client();

    assertThat(client.placeId(NAME, LAT, LNG)).contains(PLACE_ID);
    // 공백만 다르거나 좌표가 소수 5자리 아래에서만 다르면 같은 장소다
    assertThat(client.placeId("  " + NAME + " ", LAT + 0.000001, LNG)).contains(PLACE_ID);

    verify(delegate, times(1)).placeId(anyString(), anyDouble(), anyDouble());
    verify(repository).save(any(), anyString(), anyString());
    verify(repository, times(1))
        .save(ID_POLICY, store.keySet().iterator().next(), "[\"" + PLACE_ID + "\"]");
    // 무료 호출이라 사진 한도는 쓰지 않는다
    verify(repository, never()).reserve(PHOTO_POLICY);
  }

  @Test
  void 캐시_키는_이름과_소수_5자리_좌표로_만든다() {
    assertThat(PaidPlaceMapPhotoClient.canonical("  Tokyo   TOWER ", 35.65858, 139.745433))
        .isEqualTo("PID|tokyo tower|35.65858,139.74543");
    assertThat(PaidPlaceMapPhotoClient.canonical(NAME, LAT, LNG))
        .isNotEqualTo(PaidPlaceMapPhotoClient.canonical(NAME, LAT + 0.001, LNG));
  }

  @Test
  void 못_찾은_장소도_저장해서_다시_찾지_않는다() {
    given(delegate.placeId(anyString(), anyDouble(), anyDouble())).willReturn(Optional.empty());
    PaidPlaceMapPhotoClient client = client();

    assertThat(client.placeId(NAME, LAT, LNG)).isEmpty();
    assertThat(client.placeId(NAME, LAT, LNG)).isEmpty();

    verify(delegate, times(1)).placeId(anyString(), anyDouble(), anyDouble());
    assertThat(store.values().iterator().next().payload()).isEqualTo("[]");
  }

  @Test
  void 장소_ID_찾기가_실패하면_저장하지_않고_다음에_다시_찾는다() {
    given(delegate.placeId(anyString(), anyDouble(), anyDouble()))
        .willThrow(new GeneralException(PlaceErrorCode.PHOTO_SEARCH_FAILED))
        .willReturn(Optional.of(PLACE_ID));
    PaidPlaceMapPhotoClient client = client();

    assertThatThrownBy(() -> client.placeId(NAME, LAT, LNG)).isInstanceOf(GeneralException.class);
    assertThat(store).isEmpty();
    assertThat(client.placeId(NAME, LAT, LNG)).contains(PLACE_ID);
  }

  @Test
  void 저장소가_실패했거나_공급사가_막혀_있으면_못_찾은_것과_나누려고_던진다() {
    given(delegate.placeId(anyString(), anyDouble(), anyDouble()))
        .willReturn(Optional.of(PLACE_ID));
    PaidPlaceMapPhotoClient client = client();

    available.set(false);
    assertFailed(() -> client.placeId(NAME, LAT, LNG));
    available.set(true);
    given(repository.find(any(), anyString())).willThrow(new IllegalStateException("db down"));
    assertFailed(() -> client.placeId(NAME, LAT, LNG));

    verify(delegate, never()).placeId(anyString(), anyDouble(), anyDouble());
    assertThat(store).isEmpty();
  }

  @Test
  void 찾을_수_없는_입력은_저장소도_공급사도_부르지_않는다() {
    PaidPlaceMapPhotoClient client = client();

    assertThat(client.placeId(" ", LAT, LNG)).isEmpty();
    assertThat(client.placeId(NAME, 0, 0)).isEmpty();
    assertThat(client.placeId(NAME, Double.NaN, LNG)).isEmpty();

    verify(repository, never()).find(any(), anyString());
    verify(delegate, never()).placeId(anyString(), anyDouble(), anyDouble());
  }

  @Test
  void 저장해_둔_ID의_모양이_이상하면_쓰지_않는다() {
    given(delegate.placeId(anyString(), anyDouble(), anyDouble()))
        .willReturn(Optional.of("../places/x"));

    assertThat(client().placeId(NAME, LAT, LNG)).isEmpty();
  }

  // ---- 사진 정보(무료) ----

  @Test
  void 사진_정보는_한도_없이_그대로_넘긴다() {
    PlaceClientResDTO.MapPhotoRef ref = new PlaceClientResDTO.MapPhotoRef(PHOTO_NAME, null, "A");
    given(delegate.firstPhoto(PLACE_ID)).willReturn(Optional.of(ref));

    assertThat(client().firstPhoto(PLACE_ID)).contains(ref);

    verify(repository, never()).reserve(any());
    verify(repository, never()).save(any(), anyString(), anyString());
  }

  // ---- 사진 주소(유료) ----

  @Test
  void 사진_주소는_월_한도를_잡은_뒤에_부르고_저장하지_않는다() {
    given(delegate.photoUri(PHOTO_NAME, 480)).willReturn(Optional.of(PHOTO_URI));

    assertThat(client().photoUri(PHOTO_NAME, 480)).contains(PHOTO_URI);

    InOrder order = inOrder(repository, delegate);
    order.verify(repository).reserve(PHOTO_POLICY);
    order.verify(delegate).photoUri(PHOTO_NAME, 480);
    // 사진 주소는 DB에 쓰지 않는다(Google 약관)
    verify(repository, never()).save(any(), anyString(), anyString());
    verify(repository, never()).find(any(), anyString());
    assertThat(store).isEmpty();
  }

  @Test
  void 월_한도가_찼으면_유료_호출을_하지_않고_던진다() {
    given(repository.reserve(PHOTO_POLICY)).willReturn(Optional.empty());
    PaidPlaceMapPhotoClient client = client();

    assertFailed(() -> client.photoUri(PHOTO_NAME, 480));
    assertFailed(() -> client.photoUri(PHOTO_NAME, 480));

    verify(delegate, never()).photoUri(anyString(), anyInt());
  }

  @Test
  void 한도_저장소가_실패하면_유료_호출을_하지_않고_던진다() {
    given(repository.reserve(PHOTO_POLICY)).willThrow(new IllegalStateException("db down"));

    assertThatThrownBy(() -> client().photoUri(PHOTO_NAME, 480))
        .isInstanceOfSatisfying(
            GeneralException.class,
            e -> {
              assertThat(e.getErrorCode()).isEqualTo(PlaceErrorCode.PHOTO_SEARCH_FAILED);
              assertThat(e.getCause()).isNull();
            });

    verify(delegate, never()).photoUri(anyString(), anyInt());
  }

  @Test
  void 공급사가_막혀_있으면_한도를_잡지_않는다() {
    available.set(false);

    assertFailed(() -> client().photoUri(PHOTO_NAME, 480));

    verify(repository, never()).reserve(any());
    verify(delegate, never()).photoUri(anyString(), anyInt());
  }

  @Test
  void 사진_이름_모양이_이상하면_한도를_잡지_않고_빈_값이다() {
    assertThat(client().photoUri("places/x/photos/y/../z", 480)).isEmpty();
    assertThat(client().photoUri(null, 480)).isEmpty();

    verify(repository, never()).reserve(any());
    verify(delegate, never()).photoUri(any(), anyInt());
  }

  @Test
  void 유료_호출이_실패하면_그_예외를_그대로_던진다() {
    given(delegate.photoUri(PHOTO_NAME, 480))
        .willThrow(new GeneralException(PlaceErrorCode.SEARCH_TIMEOUT));

    assertThatThrownBy(() -> client().photoUri(PHOTO_NAME, 480))
        .isInstanceOfSatisfying(
            GeneralException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(PlaceErrorCode.SEARCH_TIMEOUT));
  }

  @Test
  void 켜짐_여부는_감싼_client를_따른다() {
    assertThat(client().enabled()).isTrue();
    given(delegate.enabled()).willReturn(false);
    assertThat(client().enabled()).isFalse();
  }

  private static void assertFailed(Runnable call) {
    assertThatThrownBy(call::run)
        .isInstanceOfSatisfying(
            GeneralException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(PlaceErrorCode.PHOTO_SEARCH_FAILED));
  }
}
