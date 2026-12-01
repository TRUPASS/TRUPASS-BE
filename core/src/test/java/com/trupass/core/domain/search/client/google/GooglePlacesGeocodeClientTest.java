package com.trupass.core.domain.search.client.google;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.ExpectedCount.never;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.trupass.core.domain.search.client.dto.SearchClientResDTO;
import com.trupass.core.domain.search.exception.SearchErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.net.SocketTimeoutException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/** 요청 모양(헤더 · 필드 마스크 · 본문)과 응답 매핑 · 오류 처리. 응답 본문은 모두 합성 데이터다. */
class GooglePlacesGeocodeClientTest {
  private static final String BASE = "https://places.test";
  private static final String KEY = "test-places-key";
  private static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");
  private static final String FOUND =
      """
      {"places":[{"location":{"latitude":16.0544,"longitude":108.2022},
       "formattedAddress":"베트남 다낭 하이쩌우",
       "displayName":{"text":"Hotel Da Nang Bay","languageCode":"en"}}]}
      """;

  private final RestClient.Builder builder = RestClient.builder().baseUrl(BASE);
  private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
  private final MutableClock clock = new MutableClock(NOW);

  private GooglePlacesGeocodeClient client(String key) {
    return new GooglePlacesGeocodeClient(builder.build(), key, clock);
  }

  @Test
  void 키와_필드_마스크를_헤더에_싣고_첫_결과의_좌표만_준다() {
    server
        .expect(requestTo(BASE + GooglePlacesGeocodeClient.PATH))
        .andExpect(method(HttpMethod.POST))
        .andExpect(header("X-Goog-Api-Key", KEY))
        .andExpect(header("X-Goog-FieldMask", GooglePlacesGeocodeClient.FIELD_MASK))
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
        .andExpect(jsonPath("$.textQuery").value("Hotel Da Nang Bay Da Nang"))
        .andExpect(jsonPath("$.languageCode").value("ko"))
        .andExpect(jsonPath("$.maxResultCount").value(1))
        .andExpect(jsonPath("$.includedType").value("lodging"))
        .andExpect(jsonPath("$.strictTypeFiltering").value(true))
        .andExpect(jsonPath("$.regionCode").value("VN"))
        .andRespond(withSuccess(FOUND, MediaType.APPLICATION_JSON));

    Optional<SearchClientResDTO.StayLocation> found =
        client(KEY).geocode("  Hotel Da Nang Bay Da Nang ", "VN");

    // 응답에 이름·주소가 섞여 와도 좌표만 담는다
    assertThat(found).contains(new SearchClientResDTO.StayLocation(16.0544, 108.2022));
    server.verify();
  }

  @Test
  void 나라_코드를_모르면_regionCode를_보내지_않는다() {
    server
        .expect(requestTo(BASE + GooglePlacesGeocodeClient.PATH))
        .andExpect(jsonPath("$.includedType").value("lodging"))
        .andExpect(jsonPath("$.regionCode").doesNotExist())
        .andRespond(withSuccess(FOUND, MediaType.APPLICATION_JSON));

    assertThat(client(KEY).geocode("Hotel Da Nang Bay", null)).isPresent();
    server.verify();
  }

  @Test
  void 필드_마스크는_좌표만_받는다() {
    // Google 약관상 잠시 저장할 수 있는 것은 좌표뿐이라 이름·주소는 받지 않는다
    assertThat(GooglePlacesGeocodeClient.FIELD_MASK).isEqualTo("places.location");
  }

  @Test
  void 결과가_없거나_좌표가_이상하면_빈_값이다() {
    server
        .expect(requestTo(BASE + GooglePlacesGeocodeClient.PATH))
        .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));
    server
        .expect(requestTo(BASE + GooglePlacesGeocodeClient.PATH))
        .andRespond(withSuccess("{\"places\":[]}", MediaType.APPLICATION_JSON));
    server
        .expect(requestTo(BASE + GooglePlacesGeocodeClient.PATH))
        .andRespond(
            withSuccess(
                "{\"places\":[{\"location\":{\"latitude\":0,\"longitude\":0}}]}",
                MediaType.APPLICATION_JSON));
    server
        .expect(requestTo(BASE + GooglePlacesGeocodeClient.PATH))
        .andRespond(
            withSuccess(
                "{\"places\":[{\"location\":{\"latitude\":91,\"longitude\":10}}]}",
                MediaType.APPLICATION_JSON));
    GooglePlacesGeocodeClient client = client(KEY);

    for (int i = 0; i < 4; i++) {
      assertThat(client.geocode("Hotel Nowhere", "JP")).isEmpty();
    }
    server.verify();
  }

  @Test
  void 읽을_수_없거나_빈_응답은_못_찾은_결과가_아니라_STAY_SEARCH_FAILED다() {
    // 빈 값으로 돌려주면 유료 캐시가 못 찾은 결과로 30일 저장한다
    server
        .expect(requestTo(BASE + GooglePlacesGeocodeClient.PATH))
        .andRespond(withSuccess("not json", MediaType.APPLICATION_JSON));
    server
        .expect(requestTo(BASE + GooglePlacesGeocodeClient.PATH))
        .andRespond(withSuccess("", MediaType.APPLICATION_JSON));
    GooglePlacesGeocodeClient client = client(KEY);

    for (int i = 0; i < 2; i++) {
      assertThatThrownBy(() -> client.geocode("Hotel Nowhere", "JP"))
          .isInstanceOfSatisfying(
              GeneralException.class,
              e -> assertThat(e.getErrorCode()).isEqualTo(SearchErrorCode.STAY_SEARCH_FAILED));
    }
    // 잠깐의 오류라서 막지 않는다
    assertThat(client.available()).isTrue();
    server.verify();
  }

  @Test
  void 키가_없으면_꺼져_있고_부르지_않는다() {
    server.expect(never(), requestTo(BASE + GooglePlacesGeocodeClient.PATH));
    GooglePlacesGeocodeClient client = client("  ");

    assertThat(client.enabled()).isFalse();
    assertThatThrownBy(() -> client.geocode("Hotel", "JP"))
        .isInstanceOfSatisfying(
            GeneralException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(SearchErrorCode.SEARCH_NOT_CONFIGURED));
    assertThat(client(null).enabled()).isFalse();
    server.verify();
  }

  @Test
  void 빈_검색어는_부르지_않는다() {
    server.expect(never(), requestTo(BASE + GooglePlacesGeocodeClient.PATH));

    assertThat(client(KEY).geocode(" ", "JP")).isEmpty();
    assertThat(client(KEY).geocode(null, "JP")).isEmpty();
    server.verify();
  }

  @Test
  void 긴_검색어는_200자로_자른다() {
    String longName = "a".repeat(250);
    server
        .expect(requestTo(BASE + GooglePlacesGeocodeClient.PATH))
        .andExpect(jsonPath("$.textQuery").value("a".repeat(200)))
        .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

    assertThat(client(KEY).geocode(longName, "JP")).isEmpty();
    server.verify();
  }

  @Test
  void 서버_오류는_STAY_SEARCH_FAILED이고_막지_않는다() {
    server
        .expect(requestTo(BASE + GooglePlacesGeocodeClient.PATH))
        .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));
    GooglePlacesGeocodeClient client = client(KEY);

    assertThatThrownBy(() -> client.geocode("Hotel", "JP"))
        .isInstanceOfSatisfying(
            GeneralException.class,
            e -> {
              assertThat(e.getErrorCode()).isEqualTo(SearchErrorCode.STAY_SEARCH_FAILED);
              assertThat(e.getCause()).isNull();
            });
    assertThat(client.available()).isTrue();
    server.verify();
  }

  @Test
  void 시간이_넘으면_SEARCH_TIMEOUT이다() {
    server
        .expect(requestTo(BASE + GooglePlacesGeocodeClient.PATH))
        .andRespond(withException(new SocketTimeoutException("read timed out")));

    assertThatThrownBy(() -> client(KEY).geocode("Hotel", "JP"))
        .isInstanceOfSatisfying(
            GeneralException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(SearchErrorCode.SEARCH_TIMEOUT));
    server.verify();
  }

  @ParameterizedTest
  @ValueSource(ints = {401, 403, 429})
  void 키_거절이나_한도_초과면_한_시간_동안_부르지_않는다(int status) {
    server
        .expect(requestTo(BASE + GooglePlacesGeocodeClient.PATH))
        .andRespond(withStatus(HttpStatus.valueOf(status)));
    server
        .expect(requestTo(BASE + GooglePlacesGeocodeClient.PATH))
        .andRespond(withSuccess(FOUND, MediaType.APPLICATION_JSON));
    GooglePlacesGeocodeClient client = client(KEY);

    assertThatThrownBy(() -> client.geocode("Hotel", "JP"))
        .isInstanceOfSatisfying(
            GeneralException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(SearchErrorCode.SEARCH_BUSY));
    assertThat(client.available()).isFalse();
    // 막힌 동안은 부르지 않고 바로 거절한다
    assertThatThrownBy(() -> client.geocode("Hotel", "JP"))
        .isInstanceOfSatisfying(
            GeneralException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(SearchErrorCode.SEARCH_BUSY));

    clock.advance(GooglePlacesGeocodeClient.BLOCK_AFTER_DENIED);
    assertThat(client.available()).isTrue();
    assertThat(client.geocode("Hotel", "JP")).isPresent();
    server.verify();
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
