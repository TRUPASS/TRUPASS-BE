package com.trupass.core.domain.place.client.google;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.client.ExpectedCount.manyTimes;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.anything;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.trupass.core.domain.place.client.PlaceMapPhotoClient;
import com.trupass.core.domain.place.client.dto.PlaceClientReqDTO.Point;
import com.trupass.core.domain.place.client.dto.PlaceClientResDTO.MapRating;
import com.trupass.core.domain.place.client.dto.PlaceClientResDTO.WalkRoute;
import com.trupass.core.domain.place.exception.PlaceErrorCode;
import com.trupass.core.domain.search.repository.SearchProviderCallRepository;
import com.trupass.core.domain.search.repository.SearchProviderCallRepository.Policy;
import com.trupass.core.domain.search.repository.SearchProviderCallRepository.Usage;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.net.SocketTimeoutException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/** 평점 · 도보 경로 호출의 요청 모양과 응답 해석, 한도 · 오류 처리. 응답 본문은 모두 합성 데이터다. */
class GoogleMapInfoClientsTest {
  private static final String KEY = "test-maps-key";
  private static final String BASE = "https://google.test";
  private static final String PLACE_ID = "ChIJtest_Place-01";
  private static final String DETAILS_URL = BASE + "/v1/places/" + PLACE_ID;
  private static final String MATRIX_URL = BASE + "/distanceMatrix/v2:computeRouteMatrix";
  private static final Point HOTEL = new Point(35.7126, 139.7792);
  private static final List<Point> PLACES =
      List.of(new Point(35.7154, 139.7758), new Point(35.7164, 139.7713), new Point(35.7, 139.7));
  private static final Policy POLICY =
      new Policy("google_test", Duration.ofDays(1), Integer.MAX_VALUE, 900, 120, Integer.MAX_VALUE);

  private final RestClient.Builder builder = RestClient.builder().baseUrl(BASE);
  private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
  private final SearchProviderCallRepository repository = mock(SearchProviderCallRepository.class);
  private final PlaceMapPhotoClient placeIds = mock(PlaceMapPhotoClient.class);
  private final Clock clock = Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC);

  @BeforeEach
  void setUp() {
    given(repository.reserve(any())).willReturn(Optional.of(new Usage(1, 1, 1, 1)));
    given(placeIds.placeId("美術館", 35.7154, 139.7758)).willReturn(Optional.of(PLACE_ID));
  }

  private GooglePlaceRatingClient ratings() {
    return new GooglePlaceRatingClient(placeIds, builder.build(), KEY, repository, POLICY, clock);
  }

  private GoogleWalkRouteClient walks() {
    return new GoogleWalkRouteClient(builder.build(), KEY, repository, POLICY, clock);
  }

  private void detailsRespond(String json) {
    server.expect(requestTo(DETAILS_URL)).andRespond(withSuccess(json, MediaType.APPLICATION_JSON));
  }

  // ---- 평점 ----

  @Test
  void 평점은_찾은_장소_ID로_평점_칸만_받는다() {
    server
        .expect(requestTo(DETAILS_URL))
        .andExpect(method(HttpMethod.GET))
        .andExpect(header("X-Goog-Api-Key", KEY))
        .andExpect(header("X-Goog-FieldMask", "rating,userRatingCount,googleMapsUri"))
        .andRespond(
            withSuccess(
                """
                {"rating":4.5,"userRatingCount":9214,"googleMapsUri":"https://maps.google.com/?cid=1"}
                """,
                MediaType.APPLICATION_JSON));

    assertThat(ratings().rating("美術館", 35.7154, 139.7758))
        .contains(new MapRating(4.5, 9214, "https://maps.google.com/?cid=1"));
    server.verify();
    verify(repository, never()).save(any(), any(), any());
  }

  @Test
  void 장소를_못_찾으면_유료_호출을_하지_않는다() {
    given(placeIds.placeId("없는 곳", 35.0, 139.0)).willReturn(Optional.empty());

    assertThat(ratings().rating("없는 곳", 35.0, 139.0)).isEmpty();
    verify(repository, never()).reserve(any());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{}",
        "{\"rating\":4.5}",
        "{\"userRatingCount\":10}",
        "{\"rating\":0,\"userRatingCount\":0}",
        "{\"rating\":7.1,\"userRatingCount\":3}"
      })
  void 평점이_없거나_범위를_벗어나면_비운다(String json) {
    detailsRespond(json);
    assertThat(ratings().rating("美術館", 35.7154, 139.7758)).isEmpty();
  }

  @Test
  void Google이_아닌_주소는_싣지_않는다() {
    detailsRespond(
        "{\"rating\":4,\"userRatingCount\":2,\"googleMapsUri\":\"https://evil.test/x\"}");
    assertThat(ratings().rating("美術館", 35.7154, 139.7758)).contains(new MapRating(4, 2, null));
  }

  @Test
  void 없어진_장소_ID는_빈_값이다() {
    server.expect(requestTo(DETAILS_URL)).andRespond(withStatus(HttpStatus.NOT_FOUND));
    assertThat(ratings().rating("美術館", 35.7154, 139.7758)).isEmpty();
  }

  // ---- 도보 경로 ----

  @Test
  void 도보_경로는_한_번에_묻고_길이_없거나_실패한_곳은_뺀다() {
    server
        .expect(requestTo(MATRIX_URL))
        .andExpect(method(HttpMethod.POST))
        .andExpect(header("X-Goog-Api-Key", KEY))
        .andExpect(
            header(
                "X-Goog-FieldMask",
                "originIndex,destinationIndex,status,condition,distanceMeters,duration"))
        .andExpect(jsonPath("$.travelMode").value("WALK"))
        .andExpect(jsonPath("$.routingPreference").doesNotExist())
        .andExpect(jsonPath("$.origins.length()").value(1))
        .andExpect(jsonPath("$.origins[0].waypoint.location.latLng.latitude").value(35.7126))
        .andExpect(jsonPath("$.destinations.length()").value(3))
        .andExpect(jsonPath("$.destinations[1].waypoint.location.latLng.longitude").value(139.7713))
        .andRespond(
            withSuccess(
                """
                [{"originIndex":0,"destinationIndex":2,"status":{},"condition":"ROUTE_NOT_FOUND"},
                 {"originIndex":0,"destinationIndex":1,"status":{"code":13},"condition":"ROUTE_EXISTS","distanceMeters":9,"duration":"9s"},
                 {"status":{},"condition":"ROUTE_EXISTS","distanceMeters":652,"duration":"541.2s"},
                 {"destinationIndex":9,"condition":"ROUTE_EXISTS","distanceMeters":1,"duration":"1s"}]
                """,
                MediaType.APPLICATION_JSON));

    // 0번 도착지는 번호가 빠져 온다
    assertThat(walks().walk(HOTEL, PLACES))
        .containsOnlyKeys(0)
        .containsEntry(0, new WalkRoute(542, 652));
    server.verify();
    verify(repository, times(1)).reserve(POLICY);
  }

  @Test
  void 도착지가_없으면_부르지_않고_너무_많으면_거절한다() {
    assertThat(walks().walk(HOTEL, List.of())).isEmpty();
    List<Point> many = java.util.Collections.nCopies(21, HOTEL);
    assertThatThrownBy(() -> walks().walk(HOTEL, many))
        .isInstanceOf(IllegalArgumentException.class);
    verify(repository, never()).reserve(any());
  }

  // ---- 한도와 오류 ----

  @Test
  void 한도가_찼으면_Google을_부르지_않는다() {
    given(repository.reserve(any())).willReturn(Optional.empty());
    server
        .expect(manyTimes(), anything())
        .andRespond(request -> {
          throw new AssertionError("한도가 찼는데 불렀다");
        });
    assertFails(PlaceErrorCode.MAP_INFO_FAILED);
  }

  @Test
  void 한도_저장소가_실패하면_부르지_않는다() {
    given(repository.reserve(any())).willThrow(new IllegalStateException("db down"));
    assertFails(PlaceErrorCode.MAP_INFO_FAILED);
  }

  @ParameterizedTest
  @ValueSource(ints = {401, 403, 429})
  void 거절되면_한_시간_동안_다시_부르지_않는다(int status) {
    server.expect(requestTo(MATRIX_URL)).andRespond(withStatus(HttpStatus.valueOf(status)));
    GoogleWalkRouteClient client = walks();
    for (int i = 0; i < 3; i++) {
      assertThatThrownBy(() -> client.walk(HOTEL, PLACES)).isInstanceOf(GeneralException.class);
    }
    server.verify();
    // 막힌 동안에는 한도도 쓰지 않는다
    verify(repository, times(1)).reserve(POLICY);
  }

  @Test
  void 읽을_수_없는_응답과_시간_초과는_실패로_알린다() {
    server
        .expect(requestTo(MATRIX_URL))
        .andRespond(withSuccess("not json", MediaType.APPLICATION_JSON));
    assertFails(PlaceErrorCode.MAP_INFO_FAILED);
    server.reset();
    server
        .expect(requestTo(MATRIX_URL))
        .andRespond(withException(new SocketTimeoutException("slow")));
    assertFails(PlaceErrorCode.SEARCH_TIMEOUT);
  }

  private void assertFails(PlaceErrorCode code) {
    assertThatThrownBy(() -> walks().walk(HOTEL, PLACES))
        .isInstanceOfSatisfying(
            GeneralException.class,
            e -> {
              assertThat(e.getErrorCode()).isEqualTo(code);
              assertThat(e.getCause()).isNull();
            });
  }
}
