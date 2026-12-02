package com.trupass.core.domain.place.client.google;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;
import static org.springframework.test.web.client.ExpectedCount.never;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.anything;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.headerDoesNotExist;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.trupass.core.domain.place.client.dto.PlaceClientResDTO;
import com.trupass.core.domain.place.exception.PlaceErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.net.SocketTimeoutException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/** 세 호출의 요청 모양(경로 · 헤더 · 필드 마스크 · 본문)과 응답 매핑 · 오류 처리. 응답 본문은 모두 합성 데이터다. */
class GooglePlacePhotoClientTest {
  private static final String BASE = "https://places.test";
  private static final String KEY = "test-places-key";
  private static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");
  private static final String NAME = "国立西洋美術館";
  private static final double LAT = 35.7154;
  private static final double LNG = 139.7758;
  private static final String PLACE_ID = "ChIJtest_Place-01";
  private static final String PHOTO_NAME = "places/" + PLACE_ID + "/photos/AbCd_ef-123";
  private static final String PHOTO_URI =
      "https://lh3.googleusercontent.com/place-photos/test=s480";
  private static final String DETAILS_URL = BASE + "/v1/places/" + PLACE_ID;
  private static final String MEDIA_URL =
      BASE + "/v1/" + PHOTO_NAME + "/media?maxWidthPx=480&skipHttpRedirect=true";
  private static final String DETAILS =
      """
      {"id":"%s","photos":[
        {"name":"%s","widthPx":4032,"heightPx":3024,
         "authorAttributions":[{"displayName":"  Test Author  ","uri":"https://maps.google.com/maps/contrib/1","photoUri":"https://lh3.googleusercontent.com/a/test"}],
         "flagContentUri":"https://www.google.com/local/imagery/report/?x=1",
         "googleMapsUri":"https://www.google.com/maps/place//data=!3m4!1e2!3m2!1stest"},
        {"name":"places/%s/photos/second"}]}
      """
          .formatted(PLACE_ID, PHOTO_NAME, PLACE_ID);

  private final RestClient.Builder builder = RestClient.builder().baseUrl(BASE);
  private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
  private final MutableClock clock = new MutableClock(NOW);

  private GooglePlacePhotoClient client(String key) {
    return new GooglePlacePhotoClient(builder.build(), key, clock);
  }

  // ---- 1단계: 장소 ID ----

  @Test
  void 장소_ID는_이름과_좌표_주변_사각형으로_찾고_ID만_받는다() {
    server
        .expect(requestTo(BASE + "/v1/places:searchText"))
        .andExpect(method(HttpMethod.POST))
        .andExpect(header("X-Goog-Api-Key", KEY))
        .andExpect(header("X-Goog-FieldMask", "places.id"))
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
        .andExpect(jsonPath("$.textQuery").value(NAME))
        .andExpect(jsonPath("$.pageSize").value(1))
        .andExpect(jsonPath("$.locationRestriction.rectangle.low.latitude").value(LAT - 0.0045))
        .andExpect(jsonPath("$.locationRestriction.rectangle.high.latitude").value(LAT + 0.0045))
        .andExpect(jsonPath("$.locationRestriction.rectangle.low.longitude").exists())
        .andExpect(jsonPath("$.locationRestriction.rectangle.high.longitude").exists())
        .andExpect(jsonPath("$.languageCode").doesNotExist())
        .andRespond(
            withSuccess(
                "{\"places\":[{\"id\":\"" + PLACE_ID + "\"}]}", MediaType.APPLICATION_JSON));

    assertThat(client(KEY).placeId("  " + NAME + " ", LAT, LNG)).contains(PLACE_ID);
    server.verify();
  }

  @Test
  void 필드_마스크는_무료_호출의_것_그대로다() {
    // 다른 필드를 더하면 유료 SKU가 된다
    assertThat(GooglePlacePhotoClient.SEARCH_FIELD_MASK).isEqualTo("places.id");
    assertThat(GooglePlacePhotoClient.DETAILS_FIELD_MASK).isEqualTo("id,photos");
    assertThat(GooglePlacePhotoClient.SEARCH_PATH).isEqualTo("/v1/places:searchText");
  }

  @Test
  @SuppressWarnings("unchecked")
  void 사각형의_경도_반폭은_위도에_맞춰_넓히고_위도는_범위_안으로_자른다() {
    Map<String, Object> tokyo = GooglePlacePhotoClient.searchBody(NAME, LAT, LNG).orElseThrow();
    Map<String, Object> rectangle =
        (Map<String, Object>)
            ((Map<String, Object>) tokyo.get("locationRestriction")).get("rectangle");
    Map<String, Object> low = (Map<String, Object>) rectangle.get("low");
    Map<String, Object> high = (Map<String, Object>) rectangle.get("high");
    double halfLng = 0.0045 / Math.cos(Math.toRadians(LAT));
    assertThat((double) low.get("longitude")).isCloseTo(LNG - halfLng, within(1e-9));
    assertThat((double) high.get("longitude")).isCloseTo(LNG + halfLng, within(1e-9));
    assertThat((double) low.get("latitude")).isCloseTo(LAT - 0.0045, within(1e-9));
    assertThat((double) high.get("latitude")).isCloseTo(LAT + 0.0045, within(1e-9));

    // 극지방: cos가 0.2보다 작아도 반폭은 0.0045 / 0.2까지만 넓히고, 위도는 90을 넘지 않는다
    Map<String, Object> polar = GooglePlacePhotoClient.searchBody("Pole", 89.999, 10).orElseThrow();
    Map<String, Object> polarRectangle =
        (Map<String, Object>)
            ((Map<String, Object>) polar.get("locationRestriction")).get("rectangle");
    Map<String, Object> polarLow = (Map<String, Object>) polarRectangle.get("low");
    Map<String, Object> polarHigh = (Map<String, Object>) polarRectangle.get("high");
    assertThat((double) polarHigh.get("latitude")).isEqualTo(90.0);
    assertThat((double) polarLow.get("longitude")).isCloseTo(10 - 0.0225, within(1e-9));
    assertThat((double) polarHigh.get("longitude")).isCloseTo(10 + 0.0225, within(1e-9));
  }

  @Test
  void 검색어는_200자까지만_보낸다() {
    Map<String, Object> body =
        GooglePlacePhotoClient.searchBody("가".repeat(300), LAT, LNG).orElseThrow();

    assertThat((String) body.get("textQuery")).hasSize(200);
  }

  @Test
  void 이름이_비었거나_좌표가_이상하면_부르지_않고_빈_값이다() {
    server.expect(never(), anything());
    GooglePlacePhotoClient client = client(KEY);

    assertThat(client.placeId(" ", LAT, LNG)).isEmpty();
    assertThat(client.placeId(null, LAT, LNG)).isEmpty();
    assertThat(client.placeId(NAME, 0, 0)).isEmpty();
    assertThat(client.placeId(NAME, Double.NaN, LNG)).isEmpty();
    assertThat(client.placeId(NAME, LAT, Double.POSITIVE_INFINITY)).isEmpty();
    assertThat(client.placeId(NAME, 91, LNG)).isEmpty();
    // 사각형이 경도 ±180을 넘는 곳은 건너뛴다
    assertThat(client.placeId(NAME, -16.8, 179.999)).isEmpty();
    assertThat(client.placeId(NAME, -16.8, -179.999)).isEmpty();
    server.verify();
  }

  @Test
  void 장소가_없거나_ID_모양이_이상하면_빈_값이다() {
    for (String body :
        new String[] {
          "{}",
          "{\"places\":[]}",
          "{\"places\":[{}]}",
          "{\"places\":[{\"id\":\"../v1/other\"}]}",
          "{\"places\":[{\"id\":\"ChIJ test\"}]}",
          "{\"places\":[{\"id\":\"" + "a".repeat(513) + "\"}]}"
        }) {
      server
          .expect(requestTo(BASE + "/v1/places:searchText"))
          .andRespond(withSuccess(body, MediaType.APPLICATION_JSON));
    }
    GooglePlacePhotoClient client = client(KEY);

    for (int i = 0; i < 6; i++) {
      assertThat(client.placeId(NAME, LAT, LNG)).isEmpty();
    }
    server.verify();
  }

  // ---- 2단계: 첫 사진 ----

  @Test
  void 사진_정보는_ID와_사진만_받고_첫_사진을_준다() {
    server
        .expect(requestTo(DETAILS_URL))
        .andExpect(method(HttpMethod.GET))
        .andExpect(header("X-Goog-Api-Key", KEY))
        .andExpect(header("X-Goog-FieldMask", "id,photos"))
        .andRespond(withSuccess(DETAILS, MediaType.APPLICATION_JSON));

    Optional<PlaceClientResDTO.MapPhotoRef> found = client(KEY).firstPhoto(PLACE_ID);

    assertThat(found)
        .contains(
            new PlaceClientResDTO.MapPhotoRef(
                PHOTO_NAME,
                "https://www.google.com/maps/place//data=!3m4!1e2!3m2!1stest",
                "Test Author"));
    server.verify();
  }

  @Test
  void 사진이_없거나_사진_이름이_이상하면_빈_값이다() {
    for (String body :
        new String[] {
          "{\"id\":\"" + PLACE_ID + "\"}",
          "{\"id\":\"" + PLACE_ID + "\",\"photos\":[]}",
          "{\"photos\":[{}]}",
          "{\"photos\":[{\"name\":\"places/x/photos/y/../../z\"}]}",
          "{\"photos\":[{\"name\":\"https://evil.test/places/x/photos/y\"}]}",
          "{\"photos\":[{\"name\":\"places/x/photos/y?key=1\"}]}",
          "{\"photos\":[{\"name\":\"places/x/photos/" + "y".repeat(1024) + "\"}]}"
        }) {
      server
          .expect(requestTo(DETAILS_URL))
          .andRespond(withSuccess(body, MediaType.APPLICATION_JSON));
    }
    GooglePlacePhotoClient client = client(KEY);

    for (int i = 0; i < 7; i++) {
      assertThat(client.firstPhoto(PLACE_ID)).isEmpty();
    }
    server.verify();
  }

  @Test
  void 지도_주소가_Google이_아니거나_올린_사람이_없으면_그_칸만_비운다() {
    server
        .expect(requestTo(DETAILS_URL))
        .andRespond(
            withSuccess(
                """
                {"photos":[{"name":"%s","googleMapsUri":"https://google.com.evil.test/maps",
                 "authorAttributions":[{"displayName":"  "}]}]}
                """
                    .formatted(PHOTO_NAME),
                MediaType.APPLICATION_JSON));
    server
        .expect(requestTo(DETAILS_URL))
        .andRespond(
            withSuccess(
                """
                {"photos":[{"name":"%s","googleMapsUri":"http://www.google.com/maps",
                 "authorAttributions":[{"displayName":"%s"}]}]}
                """
                    .formatted(PHOTO_NAME, "가".repeat(150)),
                MediaType.APPLICATION_JSON));
    GooglePlacePhotoClient client = client(KEY);

    assertThat(client.firstPhoto(PLACE_ID))
        .contains(new PlaceClientResDTO.MapPhotoRef(PHOTO_NAME, null, null));
    PlaceClientResDTO.MapPhotoRef longAuthor = client.firstPhoto(PLACE_ID).orElseThrow();
    assertThat(longAuthor.pageUrl()).isNull();
    assertThat(longAuthor.author()).hasSize(100);
    server.verify();
  }

  @Test
  void 지도_주소는_https이고_google_com이거나_그_하위일_때만_쓴다() {
    assertThat(GooglePlacePhotoClient.mapsUrl("https://google.com/maps/x")).isNotNull();
    assertThat(GooglePlacePhotoClient.mapsUrl("https://maps.google.com/x")).isNotNull();
    assertThat(GooglePlacePhotoClient.mapsUrl("https://www.GOOGLE.com/maps/x")).isNotNull();
    assertThat(GooglePlacePhotoClient.mapsUrl("https://notgoogle.com/maps")).isNull();
    assertThat(GooglePlacePhotoClient.mapsUrl("https://google.com.evil.test/maps")).isNull();
    assertThat(GooglePlacePhotoClient.mapsUrl("https://evil.test/?u=google.com")).isNull();
    // 호스트처럼 보이는 자리에 넣은 것(@ 앞, # 뒤)과 끝 점은 통과시키지 않는다.
    assertThat(GooglePlacePhotoClient.mapsUrl("https://google.com@evil.test/maps")).isNull();
    assertThat(GooglePlacePhotoClient.mapsUrl("https://evil.test/maps#@www.google.com")).isNull();
    assertThat(GooglePlacePhotoClient.mapsUrl("https://www.google.com./maps")).isNull();
    assertThat(GooglePlacePhotoClient.mapsUrl("javascript:alert(1)")).isNull();
    assertThat(GooglePlacePhotoClient.mapsUrl("not a url")).isNull();
    assertThat(GooglePlacePhotoClient.mapsUrl(null)).isNull();
  }

  @Test
  void 장소_ID_모양이_이상하면_사진_정보를_부르지_않는다() {
    server.expect(never(), anything());
    GooglePlacePhotoClient client = client(KEY);

    assertThat(client.firstPhoto("../places/x")).isEmpty();
    assertThat(client.firstPhoto("ChIJ?fields=*")).isEmpty();
    assertThat(client.firstPhoto("")).isEmpty();
    assertThat(client.firstPhoto(null)).isEmpty();
    server.verify();
  }

  // ---- 3단계: 사진 주소(유료) ----

  @Test
  void 사진_주소는_리다이렉트_없이_JSON으로_받는다() {
    server
        .expect(requestTo(MEDIA_URL))
        .andExpect(method(HttpMethod.GET))
        .andExpect(header("X-Goog-Api-Key", KEY))
        .andExpect(headerDoesNotExist("X-Goog-FieldMask"))
        .andRespond(
            withSuccess(
                "{\"name\":\"" + PHOTO_NAME + "/media\",\"photoUri\":\"" + PHOTO_URI + "\"}",
                MediaType.APPLICATION_JSON));

    assertThat(client(KEY).photoUri(PHOTO_NAME, 480)).contains(PHOTO_URI);
    server.verify();
  }

  @Test
  void 받은_주소가_https_googleusercontent가_아니면_빈_값이다() {
    for (String uri :
        new String[] {
          "http://lh3.googleusercontent.com/p/x",
          "https://lh3.googleusercontent.com.evil.test/p/x",
          "https://evilgoogleusercontent.com/p/x",
          "https://evil.test/p/x",
          "javascript:alert(1)",
          "https://lh3.googleusercontent.com/" + "a".repeat(2048)
        }) {
      server
          .expect(requestTo(MEDIA_URL))
          .andRespond(withSuccess("{\"photoUri\":\"" + uri + "\"}", MediaType.APPLICATION_JSON));
    }
    server.expect(requestTo(MEDIA_URL)).andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));
    GooglePlacePhotoClient client = client(KEY);

    for (int i = 0; i < 7; i++) {
      assertThat(client.photoUri(PHOTO_NAME, 480)).isEmpty();
    }
    server.verify();
  }

  @Test
  void 사진_주소의_호스트는_주소를_풀어서_본다() {
    // 문자열 앞부분이나 포함 여부로 보면 통과하는 모양들이다. 실제로 열리는 호스트로 판단해야 한다.
    for (String uri :
        new String[] {
          "https://lh3.googleusercontent.com@evil.test/p/x",
          "https://lh3.googleusercontent.com:443@evil.test/p/x",
          "https://evil.test/p/x#@lh3.googleusercontent.com",
          "https://evil.test/p/x?u=https://lh3.googleusercontent.com/p/x",
          "https://evil.test\\@lh3.googleusercontent.com/p/x",
          "https://lh3.googleusercontent.com./p/x",
          "//lh3.googleusercontent.com/p/x"
        }) {
      assertThat(GooglePlacePhotoClient.photoUrl(uri)).as(uri).isNull();
    }
    assertThat(GooglePlacePhotoClient.photoUrl("https://LH3.GoogleUserContent.com/p/x"))
        .isEqualTo("https://LH3.GoogleUserContent.com/p/x");
    assertThat(GooglePlacePhotoClient.photoUrl("https://googleusercontent.com/p/x")).isNotNull();
  }

  @Test
  void 사진_이름_모양이_이상하면_사진_주소를_부르지_않는다() {
    server.expect(never(), anything());
    GooglePlacePhotoClient client = client(KEY);

    assertThat(client.photoUri("places/x/photos/y/../../../v1/places/z", 480)).isEmpty();
    assertThat(client.photoUri("places/x/photos/y?key=1", 480)).isEmpty();
    assertThat(client.photoUri("https://evil.test/places/x/photos/y", 480)).isEmpty();
    assertThat(client.photoUri("places/x/photos/{y}", 480)).isEmpty();
    assertThat(client.photoUri(null, 480)).isEmpty();
    server.verify();
  }

  @Test
  void 너비는_1에서_4800_사이로_맞춘다() {
    server
        .expect(requestTo(BASE + "/v1/" + PHOTO_NAME + "/media?maxWidthPx=1&skipHttpRedirect=true"))
        .andRespond(
            withSuccess("{\"photoUri\":\"" + PHOTO_URI + "\"}", MediaType.APPLICATION_JSON));
    server
        .expect(
            requestTo(BASE + "/v1/" + PHOTO_NAME + "/media?maxWidthPx=4800&skipHttpRedirect=true"))
        .andRespond(
            withSuccess("{\"photoUri\":\"" + PHOTO_URI + "\"}", MediaType.APPLICATION_JSON));
    GooglePlacePhotoClient client = client(KEY);

    assertThat(client.photoUri(PHOTO_NAME, 0)).isPresent();
    assertThat(client.photoUri(PHOTO_NAME, 99_999)).isPresent();
    server.verify();
  }

  // ---- 공통: 키 · 오류 ----

  @Test
  void 키가_비어_있으면_꺼져_있고_부르지_않는다() {
    server.expect(never(), anything());
    GooglePlacePhotoClient client = client("  ");

    assertThat(client.enabled()).isFalse();
    assertThat(client(null).enabled()).isFalse();
    assertThatThrownBy(() -> client.placeId(NAME, LAT, LNG))
        .isInstanceOfSatisfying(
            GeneralException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(PlaceErrorCode.SEARCH_NOT_CONFIGURED));
    assertThatThrownBy(() -> client.firstPhoto(PLACE_ID)).isInstanceOf(GeneralException.class);
    assertThatThrownBy(() -> client.photoUri(PHOTO_NAME, 480)).isInstanceOf(GeneralException.class);
    server.verify();
  }

  @ParameterizedTest
  @ValueSource(ints = {401, 403, 429})
  void 키_오류나_한도_초과를_받으면_한_시간_동안_세_호출_모두_부르지_않는다(int status) {
    server
        .expect(requestTo(DETAILS_URL))
        .andRespond(
            withStatus(HttpStatus.valueOf(status))
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"error\":{\"message\":\"API key " + KEY + " denied\"}}"));
    server
        .expect(requestTo(DETAILS_URL))
        .andRespond(withSuccess(DETAILS, MediaType.APPLICATION_JSON));
    GooglePlacePhotoClient client = client(KEY);
    assertThat(client.enabled()).isTrue();
    assertThat(client.available()).isTrue();

    assertThatThrownBy(() -> client.firstPhoto(PLACE_ID))
        .isInstanceOfSatisfying(
            GeneralException.class,
            e -> {
              assertThat(e.getErrorCode()).isEqualTo(PlaceErrorCode.PHOTO_SEARCH_FAILED);
              // 원인과 키를 싣지 않는다
              assertThat(e.getCause()).isNull();
              assertThat(String.valueOf(e.getMessage())).doesNotContain(KEY);
            });

    assertThat(client.available()).isFalse();
    // 막힌 동안은 세 호출 모두 서버에 가지 않는다
    assertThatThrownBy(() -> client.placeId(NAME, LAT, LNG)).isInstanceOf(GeneralException.class);
    assertThatThrownBy(() -> client.firstPhoto(PLACE_ID)).isInstanceOf(GeneralException.class);
    assertThatThrownBy(() -> client.photoUri(PHOTO_NAME, 480)).isInstanceOf(GeneralException.class);

    clock.advance(GooglePlacePhotoClient.BLOCK_AFTER_DENIED.minusSeconds(1));
    assertThat(client.available()).isFalse();
    clock.advance(Duration.ofSeconds(1));
    assertThat(client.available()).isTrue();
    assertThat(client.firstPhoto(PLACE_ID)).isPresent();
    server.verify();
  }

  @Test
  void 다른_오류는_실패로_돌리고_막지는_않는다() {
    server.expect(requestTo(DETAILS_URL)).andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));
    server.expect(requestTo(DETAILS_URL)).andRespond(withStatus(HttpStatus.BAD_REQUEST));
    server
        .expect(requestTo(DETAILS_URL))
        .andRespond(withSuccess(DETAILS, MediaType.APPLICATION_JSON));
    GooglePlacePhotoClient client = client(KEY);

    for (int i = 0; i < 2; i++) {
      assertThatThrownBy(() -> client.firstPhoto(PLACE_ID))
          .isInstanceOfSatisfying(
              GeneralException.class,
              e -> assertThat(e.getErrorCode()).isEqualTo(PlaceErrorCode.PHOTO_SEARCH_FAILED));
      assertThat(client.available()).isTrue();
    }
    assertThat(client.firstPhoto(PLACE_ID)).isPresent();
    server.verify();
  }

  @Test
  void 장소_ID가_없어졌으면_사진이_없는_것으로_보고_다른_호출의_404는_실패다() {
    server
        .expect(requestTo(DETAILS_URL))
        .andRespond(
            withStatus(HttpStatus.NOT_FOUND)
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"error\":{\"code\":404}}"));
    server.expect(requestTo(MEDIA_URL)).andRespond(withStatus(HttpStatus.NOT_FOUND));
    GooglePlacePhotoClient client = client(KEY);

    assertThat(client.firstPhoto(PLACE_ID)).isEmpty();
    assertFailed(() -> client.photoUri(PHOTO_NAME, 480));
    assertThat(client.available()).isTrue();
    server.verify();
  }

  @Test
  void 응답이_늦으면_타임아웃으로_돌린다() {
    server
        .expect(requestTo(BASE + "/v1/places:searchText"))
        .andRespond(withException(new SocketTimeoutException("Read timed out")));

    assertThatThrownBy(() -> client(KEY).placeId(NAME, LAT, LNG))
        .isInstanceOfSatisfying(
            GeneralException.class,
            e -> {
              assertThat(e.getErrorCode()).isEqualTo(PlaceErrorCode.SEARCH_TIMEOUT);
              assertThat(e.getCause()).isNull();
            });
  }

  @Test
  void 본문이_비었거나_읽을_수_없으면_못_찾은_것이_아니라_실패다() {
    // 못 찾은 것으로 보면 캐시에 오래 남는다
    server
        .expect(requestTo(BASE + "/v1/places:searchText"))
        .andRespond(withSuccess("", MediaType.APPLICATION_JSON));
    server
        .expect(requestTo(BASE + "/v1/places:searchText"))
        .andRespond(withSuccess("<html>error</html>", MediaType.TEXT_HTML));
    server.expect(requestTo(DETAILS_URL)).andRespond(withSuccess("", MediaType.APPLICATION_JSON));
    server
        .expect(requestTo(DETAILS_URL))
        .andRespond(withSuccess("{\"photos\":\"x\"}", MediaType.APPLICATION_JSON));
    server.expect(requestTo(MEDIA_URL)).andRespond(withSuccess("null", MediaType.APPLICATION_JSON));
    GooglePlacePhotoClient client = client(KEY);

    assertFailed(() -> client.placeId(NAME, LAT, LNG));
    assertFailed(() -> client.placeId(NAME, LAT, LNG));
    assertFailed(() -> client.firstPhoto(PLACE_ID));
    assertFailed(() -> client.firstPhoto(PLACE_ID));
    assertFailed(() -> client.photoUri(PHOTO_NAME, 480));
    assertThat(client.available()).isTrue();
    server.verify();
  }

  private static void assertFailed(Runnable call) {
    assertThatThrownBy(call::run)
        .isInstanceOfSatisfying(
            GeneralException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(PlaceErrorCode.PHOTO_SEARCH_FAILED));
  }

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
