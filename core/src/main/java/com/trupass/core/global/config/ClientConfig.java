package com.trupass.core.global.config;

import com.trupass.core.domain.auth.client.GoogleAuthClient;
import com.trupass.core.domain.auth.client.google.GoogleIdTokenClient;
import com.trupass.core.domain.mandate.client.AuditClient;
import com.trupass.core.domain.mandate.client.localfile.LocalFileAuditClient;
import com.trupass.core.domain.mandate.client.s3.S3AuditClient;
import com.trupass.core.domain.merchant.client.MerchantClient;
import com.trupass.core.domain.merchant.client.duffel.DuffelMerchantClient;
import com.trupass.core.domain.merchant.client.mock.MockMerchantClient;
import com.trupass.core.domain.payment.client.PaymentClient;
import com.trupass.core.domain.payment.client.mock.MockPgClient;
import com.trupass.core.domain.payment.client.toss.TossPaymentClient;
import com.trupass.core.domain.place.client.LinkPreviewClient;
import com.trupass.core.domain.place.client.PlaceSelectionClient;
import com.trupass.core.domain.place.client.PlaceWebSearchClient;
import com.trupass.core.domain.place.client.PlaceWebSearchClients;
import com.trupass.core.domain.place.client.ReviewLinkClient;
import com.trupass.core.domain.place.client.agent.AgentPlaceSelectionClient;
import com.trupass.core.domain.place.client.exa.ExaPlaceWebSearchClient;
import com.trupass.core.domain.place.client.kakao.KakaoReviewLinkClient;
import com.trupass.core.domain.place.client.mock.MockPlaceSelectionClient;
import com.trupass.core.domain.place.client.mock.MockPlaceWebSearchClient;
import com.trupass.core.domain.place.client.mock.MockReviewLinkClient;
import com.trupass.core.domain.place.client.opengraph.OpenGraphLinkPreviewClient;
import com.trupass.core.domain.place.client.searxng.SearxngPlaceWebSearchClient;
import com.trupass.core.domain.place.client.tavily.TavilyPlaceWebSearchClient;
import com.trupass.core.domain.search.client.FlightSearchClient;
import com.trupass.core.domain.search.client.StaySearchClient;
import com.trupass.core.domain.search.client.duffel.DuffelFlightSearchClient;
import com.trupass.core.domain.search.client.liteapi.LiteApiStaySearchClient;
import com.trupass.core.domain.trip.client.AgentClient;
import com.trupass.core.domain.trip.client.http.HttpAgentClient;
import java.time.Duration;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

/**
 * 외부 연동 구현체를 설정 한 줄로 고른다. service는 인터페이스({@code XxxClient})만 알고, 구현체는 여기서만 연결한다(ArchUnit이 검사).
 *
 * <ul>
 *   <li>{@code trupass.clients.merchant} = mock | duffel
 *   <li>{@code trupass.clients.payment} = mock | toss
 *   <li>{@code trupass.clients.audit} = localfile | s3
 *   <li>{@code trupass.clients.flight-search} = duffel
 *   <li>{@code trupass.clients.stay-search} = liteapi
 *   <li>{@code trupass.clients.place-web-search} = mock | searxng | tavily | exa
 *   <li>{@code trupass.clients.review-link} = mock | kakao
 *   <li>{@code trupass.clients.place-selection} = agent | mock
 * </ul>
 *
 * <p>검색과 agent는 응답이 느려서(Duffel 최대 20초, Gemini 수 초) 공통 read-timeout(5초) 대신 각자 타임아웃을 쓴다.
 */
@Configuration(proxyBeanMethods = false)
public class ClientConfig {

  @Bean
  MerchantClient merchantClient(
      TrupassProperties properties, RestClient.Builder restClientBuilder) {
    return switch (properties.clients().merchant()) {
      case MOCK ->
          new MockMerchantClient(
              restClientBuilder
                  .clone()
                  .baseUrl(properties.services().mockMerchantBaseUrl())
                  .build());
      case DUFFEL -> new DuffelMerchantClient();
    };
  }

  @Bean
  PaymentClient paymentClient(TrupassProperties properties) {
    return switch (properties.clients().payment()) {
      case MOCK -> new MockPgClient();
      case TOSS -> new TossPaymentClient();
    };
  }

  @Bean
  AuditClient auditClient(TrupassProperties properties) {
    return switch (properties.clients().audit()) {
      case LOCALFILE -> new LocalFileAuditClient(properties.audit().localDir());
      case S3 -> new S3AuditClient();
    };
  }

  @Bean
  AgentClient agentClient(TrupassProperties properties, RestClient.Builder restClientBuilder) {
    var services = properties.services();
    return new HttpAgentClient(
        restClientBuilder
            .clone()
            .baseUrl(services.agentBaseUrl())
            .requestFactory(
                RestClientConfig.requestFactory(
                    properties.http().connectTimeout(), services.agentReadTimeout()))
            .build(),
        services.agentInternalApiKey());
  }

  @Bean
  FlightSearchClient flightSearchClient(
      TrupassProperties properties, RestClient.Builder restClientBuilder) {
    var search = properties.search();
    return switch (properties.clients().flightSearch()) {
      case DUFFEL ->
          new DuffelFlightSearchClient(
              searchRestClient(restClientBuilder, properties, search.duffel().baseUrl()),
              search.duffel().accessToken());
    };
  }

  @Bean
  StaySearchClient staySearchClient(
      TrupassProperties properties, RestClient.Builder restClientBuilder) {
    var search = properties.search();
    return switch (properties.clients().staySearch()) {
      case LITEAPI ->
          new LiteApiStaySearchClient(
              searchRestClient(restClientBuilder, properties, search.liteapi().baseUrl()),
              search.liteapi().apiKey());
    };
  }

  private static RestClient searchRestClient(
      RestClient.Builder builder, TrupassProperties properties, String baseUrl) {
    return builder
        .clone()
        .baseUrl(baseUrl)
        .requestFactory(
            RestClientConfig.requestFactory(
                properties.http().connectTimeout(), properties.search().readTimeout()))
        .build();
  }

  /**
   * 웹 근거 검색 엔진은 모두 만들어 두고 설정 값으로 하나를 기본으로 고른다. 로컬 비교 API({@code /internal/dev/place-search})가 키·주소가
   * 있는 다른 엔진도 이름으로 부를 수 있게 하려는 것이다.
   */
  @Bean
  PlaceWebSearchClients placeWebSearchClients(
      TrupassProperties properties, RestClient.Builder restClientBuilder) {
    var places = properties.places();
    Duration timeout = places.readTimeout();
    PlaceWebSearchClient mock = new MockPlaceWebSearchClient();
    PlaceWebSearchClient searxng =
        new SearxngPlaceWebSearchClient(
            restClient(restClientBuilder, properties, places.searxng().baseUrl(), timeout),
            places.searxng().baseUrl());
    PlaceWebSearchClient tavily =
        new TavilyPlaceWebSearchClient(
            restClient(restClientBuilder, properties, places.tavily().baseUrl(), timeout),
            places.tavily().apiKey());
    PlaceWebSearchClient exa =
        new ExaPlaceWebSearchClient(
            restClient(restClientBuilder, properties, places.exa().baseUrl(), timeout),
            places.exa().apiKey(),
            places.exa().searchType());
    PlaceWebSearchClient primary =
        switch (properties.clients().placeWebSearch()) {
          case MOCK -> mock;
          case SEARXNG -> searxng;
          case TAVILY -> tavily;
          case EXA -> exa;
        };
    return new PlaceWebSearchClients(primary, List.of(mock, searxng, tavily, exa));
  }

  @Bean
  ReviewLinkClient reviewLinkClient(
      TrupassProperties properties, RestClient.Builder restClientBuilder) {
    var places = properties.places();
    return switch (properties.clients().reviewLink()) {
      case MOCK -> new MockReviewLinkClient();
      case KAKAO ->
          new KakaoReviewLinkClient(
              restClient(
                  restClientBuilder, properties, places.kakao().baseUrl(), places.readTimeout()),
              places.kakao().restApiKey());
    };
  }

  /** 장소 추천의 LLM 선정. 검색 추천과 같은 agent를 부르고, 타임아웃만 따로 둔다(넘으면 규칙 순위로 고른다). */
  @Bean
  PlaceSelectionClient placeSelectionClient(
      TrupassProperties properties, RestClient.Builder restClientBuilder) {
    var services = properties.services();
    return switch (properties.clients().placeSelection()) {
      case AGENT ->
          new AgentPlaceSelectionClient(
              restClient(
                  restClientBuilder,
                  properties,
                  services.agentBaseUrl(),
                  properties.places().selectionTimeout()),
              services.agentInternalApiKey());
      case MOCK -> new MockPlaceSelectionClient();
    };
  }

  @Bean
  LinkPreviewClient linkPreviewClient(
      TrupassProperties properties, RestClient.Builder restClientBuilder) {
    var linkPreview = properties.places().linkPreview();
    // 연결 직전 DNS 결과를 검사하는 전용 요청 팩토리(SSRF·DNS 재바인딩 방어). 리다이렉트는 client가 직접 따라가며 다시 검사한다.
    RestClient restClient =
        restClientBuilder
            .clone()
            .requestFactory(
                OpenGraphLinkPreviewClient.requestFactory(
                    properties.http().connectTimeout(), linkPreview.readTimeout()))
            .build();
    return new OpenGraphLinkPreviewClient(
        restClient, linkPreview.maxBytes(), OpenGraphLinkPreviewClient.publicHostsOnly());
  }

  private static RestClient restClient(
      RestClient.Builder builder, TrupassProperties properties, String baseUrl, Duration timeout) {
    RestClient.Builder clone =
        builder
            .clone()
            .requestFactory(
                RestClientConfig.requestFactory(properties.http().connectTimeout(), timeout));
    return (baseUrl == null || baseUrl.isBlank() ? clone : clone.baseUrl(baseUrl.strip())).build();
  }

  @Bean
  GoogleAuthClient googleAuthClient(TrupassProperties properties) {
    return new GoogleIdTokenClient(
        properties.auth().google().clientIds(),
        properties.http().connectTimeout(),
        properties.http().readTimeout());
  }
}
