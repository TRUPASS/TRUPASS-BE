package com.trupass.core.global.config;

import com.trupass.core.domain.auth.client.GoogleAuthClient;
import com.trupass.core.domain.auth.client.google.GoogleIdTokenClient;
import com.trupass.core.domain.document.client.MailClient;
import com.trupass.core.domain.document.client.mock.MockMailClient;
import com.trupass.core.domain.document.client.ses.SesMailClient;
import com.trupass.core.domain.mandate.client.AuditClient;
import com.trupass.core.domain.mandate.client.localfile.LocalFileAuditClient;
import com.trupass.core.domain.mandate.client.s3.S3AuditClient;
import com.trupass.core.domain.merchant.client.MerchantClient;
import com.trupass.core.domain.merchant.client.duffel.DuffelMerchantClient;
import com.trupass.core.domain.merchant.client.liteapi.LiteApiMerchantClient;
import com.trupass.core.domain.merchant.client.mock.MockMerchantClient;
import com.trupass.core.domain.merchant.client.supplier.SupplierContact;
import com.trupass.core.domain.merchant.client.supplier.SupplierMerchantClient;
import com.trupass.core.domain.ops.client.DisabledOpsAlertClient;
import com.trupass.core.domain.ops.client.OpsAlertClient;
import com.trupass.core.domain.ops.client.webhook.WebhookOpsAlertClient;
import com.trupass.core.domain.passkey.client.WebAuthnVerifier;
import com.trupass.core.domain.passkey.client.webauthn4j.Webauthn4jVerifier;
import com.trupass.core.domain.payment.client.PaymentClient;
import com.trupass.core.domain.payment.client.mock.MockPgClient;
import com.trupass.core.domain.payment.client.toss.TossPaymentClient;
import com.trupass.core.domain.place.client.LinkPreviewClient;
import com.trupass.core.domain.place.client.PlaceImageClient;
import com.trupass.core.domain.place.client.PlaceMapPhotoClient;
import com.trupass.core.domain.place.client.PlaceRatingClient;
import com.trupass.core.domain.place.client.PlaceSelectionClient;
import com.trupass.core.domain.place.client.PlaceWebSearchClient;
import com.trupass.core.domain.place.client.PlaceWebSearchClients;
import com.trupass.core.domain.place.client.ReviewLinkClient;
import com.trupass.core.domain.place.client.WalkRouteClient;
import com.trupass.core.domain.place.client.agent.AgentPlaceSelectionClient;
import com.trupass.core.domain.place.client.exa.ExaPlaceWebSearchClient;
import com.trupass.core.domain.place.client.google.GooglePlacePhotoClient;
import com.trupass.core.domain.place.client.google.GooglePlaceRatingClient;
import com.trupass.core.domain.place.client.google.GoogleWalkRouteClient;
import com.trupass.core.domain.place.client.google.PaidPlaceMapPhotoClient;
import com.trupass.core.domain.place.client.kakao.KakaoPlaceImageClient;
import com.trupass.core.domain.place.client.kakao.KakaoReviewLinkClient;
import com.trupass.core.domain.place.client.memory.CachedLinkPreviewClient;
import com.trupass.core.domain.place.client.memory.CachedPlaceImageClient;
import com.trupass.core.domain.place.client.memory.CachedReviewLinkClient;
import com.trupass.core.domain.place.client.mock.DisabledPlaceMapInfo;
import com.trupass.core.domain.place.client.mock.MockPlaceImageClient;
import com.trupass.core.domain.place.client.mock.MockPlaceSelectionClient;
import com.trupass.core.domain.place.client.mock.MockPlaceWebSearchClient;
import com.trupass.core.domain.place.client.mock.MockReviewLinkClient;
import com.trupass.core.domain.place.client.opengraph.OpenGraphLinkPreviewClient;
import com.trupass.core.domain.place.client.searxng.SearxngPlaceWebSearchClient;
import com.trupass.core.domain.place.client.tavily.TavilyPlaceWebSearchClient;
import com.trupass.core.domain.search.client.FlightSearchClient;
import com.trupass.core.domain.search.client.FxRateClients;
import com.trupass.core.domain.search.client.StayGeocodeClient;
import com.trupass.core.domain.search.client.StaySearchClient;
import com.trupass.core.domain.search.client.TravelInfoClient;
import com.trupass.core.domain.search.client.composite.CompositeFlightSearchClient;
import com.trupass.core.domain.search.client.composite.CompositeStaySearchClient;
import com.trupass.core.domain.search.client.duffel.DuffelFlightSearchClient;
import com.trupass.core.domain.search.client.fx.FrankfurterFxRateClient;
import com.trupass.core.domain.search.client.fx.OpenErApiFxRateClient;
import com.trupass.core.domain.search.client.google.GooglePlacesGeocodeClient;
import com.trupass.core.domain.search.client.ignav.IgnavFlightSearchClient;
import com.trupass.core.domain.search.client.kiwi.KiwiFlightSearchClient;
import com.trupass.core.domain.search.client.liteapi.LiteApiStaySearchClient;
import com.trupass.core.domain.search.client.mofa.MofaTravelInfoClient;
import com.trupass.core.domain.search.client.myrealtrip.MyRealTripFlightSearchClient;
import com.trupass.core.domain.search.client.myrealtrip.MyRealTripMcp;
import com.trupass.core.domain.search.client.myrealtrip.MyRealTripStaySearchClient;
import com.trupass.core.domain.search.client.paid.PaidFlightSearchClient;
import com.trupass.core.domain.search.client.paid.PaidStayGeocodeClient;
import com.trupass.core.domain.search.client.paid.PaidStaySearchClient;
import com.trupass.core.domain.search.client.serpapi.SerpApiStaySearchClient;
import com.trupass.core.domain.search.repository.SearchProviderCallRepository;
import com.trupass.core.domain.search.service.KrwConverter;
import com.trupass.core.domain.trip.client.AgentClient;
import com.trupass.core.domain.trip.client.http.HttpAgentClient;
import com.trupass.core.global.common.Money;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.sesv2.SesV2Client;

/**
 * 외부 연동 구현체를 설정 한 줄로 고른다. service는 인터페이스({@code XxxClient})만 알고, 구현체는 여기서만 연결한다(ArchUnit이 검사).
 *
 * <ul>
 *   <li>{@code trupass.clients.merchant} = mock | supplier(항공은 Duffel, 숙소는 LiteAPI. {@code
 *       trupass.supplier.contact-*}와 {@code trupass.checkout.lease=7m}이 필요하다)
 *   <li>{@code trupass.clients.payment} = mock | toss (토스 자동결제 승인은 최대 60초라 read-timeout을 따로 둔다)
 *   <li>{@code trupass.clients.audit} = localfile | s3 (s3면 trupass.audit.s3.bucket이 있어야 뜬다)
 *   <li>{@code trupass.clients.mail} = mock | ses (ses면 trupass.documents.mail.from이 있어야 뜬다. mock은
 *       보내지 않는다)
 *   <li>{@code trupass.clients.flight-search} = duffel (기본 공급사)
 *   <li>{@code trupass.clients.stay-search} = liteapi (기본 공급사)
 *   <li>{@code trupass.clients.place-web-search} = mock | searxng | tavily | exa
 *   <li>{@code trupass.clients.review-link} = mock | kakao (후기와 장소 대표 사진을 함께 고른다. 같은 카카오 키를 쓴다)
 *   <li>{@code trupass.places.review-cache-ttl}(기본 48시간) 동안 후기 · 대표 사진 검색 결과(kakao일 때)와 후기 원문 대표
 *       이미지 주소를 서버 메모리에 두고 다시 쓴다. 0 이하면 끈다({@code review-ttl}과는 상관없다).
 *   <li>{@code trupass.clients.place-selection} = agent | mock
 *   <li>{@code trupass.search.kiwi.enabled} = true면 항공 검색에 Kiwi.com을 더한다.
 *   <li>{@code trupass.search.myrealtrip.enabled} = true면 항공·숙소 검색에 마이리얼트립을 더한다.
 *   <li>{@code trupass.search.ignav.enabled} = true이고 키가 있으면 항공 검색에 Ignav(유료)를 더한다. 같은 조건은 캐시하고 한도를
 *       넘으면 부르지 않는다.
 *   <li>{@code trupass.search.serpapi.enabled} = true이고 키가 있으면 숙소 검색에 Google Hotels(SerpApi, 유료)를
 *       더한다. 같은 조건은 캐시하고 한도를 넘으면 부르지 않는다.
 *   <li>{@code trupass.search.fx.enabled} = true면 외화 요금을 실시간 환율(Frankfurter → ExchangeRate-API)로
 *       바꾼다. 꺼지면 고정 환율이다.
 *   <li>{@code trupass.search.google-places.api-key}가 있으면 좌표가 없는 숙소 위치를 Google Places(유료)로 찾는다. 같은
 *       검색어는 캐시하고 월 한도를 넘으면 부르지 않는다. 없으면 부르지 않는다.
 *   <li>{@code trupass.places.google-photo.enabled} = true이고 위의 Google Places 키가 있으면, 이미지 검색으로 사진을
 *       못 찾은 추천 장소의 사진을 Google Places(사진 주소만 유료)로 채운다. 월 한도를 넘으면 부르지 않는다.
 *   <li>{@code trupass.search.mofa.service-key}가 있으면 목적지 여행경보·무비자 표식을 외교부 공공데이터로 채운다. 없으면 부르지 않는다.
 *   <li>{@code trupass.passkey.rp-id}와 허용 origin이 맞으면 패스키 응답을 webauthn4j로 검증한다. 없거나 틀리면 서버는 뜨지만 패스키
 *       API와 민감 동작이 {@code PASSKEY503_2}로 닫힌다.
 * </ul>
 *
 * <p>추가 공급사는 약관상 상업적 이용에 제한이 있어 기본으로 꺼 둔다. 켜면 기본 공급사와 동시에 부르고 결과를 합친다. 한 곳이 실패해도 나머지 결과로 진행한다.
 *
 * <p>검색과 agent는 응답이 느려서(Duffel 최대 20초, Gemini 수 초) 공통 read-timeout(5초) 대신 각자 타임아웃을 쓴다.
 */
@Configuration(proxyBeanMethods = false)
public class ClientConfig {
  private static final Logger log = LoggerFactory.getLogger(ClientConfig.class);

  @Bean
  MerchantClient merchantClient(
      TrupassProperties properties,
      RestClient.Builder restClientBuilder,
      KrwConverter krwConverter,
      Clock clock,
      @Value("${trupass.checkout.flight-merchant-id:A}") String flightMerchantId,
      @Value("${trupass.checkout.stay-merchant-id:B}") String stayMerchantId,
      @Value("${trupass.checkout.lease:2m}") Duration checkoutLease) {
    MockMerchantClient mock =
        new MockMerchantClient(
            restClientBuilder.clone().baseUrl(properties.services().mockMerchantBaseUrl()).build(),
            flightMerchantId,
            stayMerchantId);
    return switch (properties.clients().merchant()) {
      case MOCK -> mock;
      case SUPPLIER ->
          supplierMerchantClient(
              properties, restClientBuilder, krwConverter::toKrw, clock, checkoutLease, mock);
    };
  }

  /**
   * 항공은 Duffel, 숙소는 LiteAPI. 키 · 연락처가 없으면 기동을 멈춘다.
   *
   * <p>주문을 맡은 시간({@code trupass.checkout.lease})이 단계 하나보다 짧으면, 예약 응답을 기다리는 사이 다른 실행자가 넘겨받아 결과를 모르는
   * 주문이 된다. 그래서 짧으면 기동을 멈춘다.
   */
  private static MerchantClient supplierMerchantClient(
      TrupassProperties properties,
      RestClient.Builder builder,
      UnaryOperator<Money> toKrw,
      Clock clock,
      Duration checkoutLease,
      MerchantClient mock) {
    var supplier = properties.supplier();
    // 단계 하나에서 가장 오래 걸리는 경우: 예약 호출 두 번과 그 앞뒤 조회 네 번.
    Duration longestStep =
        supplier.bookingTimeout().multipliedBy(2).plus(supplier.readTimeout().multipliedBy(4));
    if (checkoutLease.compareTo(longestStep) < 0) {
      throw new IllegalStateException(
          "trupass.clients.merchant=supplier 이면 trupass.checkout.lease(TRUPASS_CHECKOUT_LEASE)가 "
              + longestStep.toSeconds()
              + "초 이상이어야 한다. 예: 7m");
    }
    SupplierContact contact =
        new SupplierContact(supplier.contactEmail().strip(), supplier.contactPhone().strip());
    String duffelUrl = properties.search().duffel().baseUrl();
    String liteapiUrl = supplier.liteapiBookingBaseUrl();
    return new SupplierMerchantClient(
        new DuffelMerchantClient(
            supplierRestClient(properties, builder, duffelUrl, supplier.readTimeout()),
            supplierRestClient(properties, builder, duffelUrl, supplier.bookingTimeout()),
            properties.search().duffel().accessToken(),
            contact,
            toKrw,
            clock),
        new LiteApiMerchantClient(
            supplierRestClient(properties, builder, liteapiUrl, supplier.readTimeout()),
            supplierRestClient(properties, builder, liteapiUrl, supplier.bookingTimeout()),
            properties.search().liteapi().apiKey(),
            contact,
            toKrw,
            clock),
        mock);
  }

  private static RestClient supplierRestClient(
      TrupassProperties properties, RestClient.Builder builder, String baseUrl, Duration timeout) {
    return builder
        .clone()
        .baseUrl(baseUrl)
        .requestFactory(
            RestClientConfig.requestFactory(properties.http().connectTimeout(), timeout))
        .build();
  }

  @Bean
  PaymentClient paymentClient(TrupassProperties properties, RestClient.Builder restClientBuilder) {
    return switch (properties.clients().payment()) {
      case MOCK -> new MockPgClient();
      case TOSS -> {
        var toss = properties.payment().toss();
        yield new TossPaymentClient(
            restClientBuilder
                .clone()
                .baseUrl(toss.baseUrl())
                .requestFactory(
                    RestClientConfig.requestFactory(
                        properties.http().connectTimeout(), toss.readTimeout()))
                .build(),
            toss.secretKey());
      }
    };
  }

  @Bean
  AuditClient auditClient(TrupassProperties properties) {
    return switch (properties.clients().audit()) {
      case LOCALFILE -> new LocalFileAuditClient(properties.audit().localDir());
      case S3 -> s3AuditClient(properties.audit().s3());
    };
  }

  @Bean
  MailClient mailClient(TrupassProperties properties) {
    return switch (properties.clients().mail()) {
      case MOCK -> new MockMailClient();
      case SES -> sesMailClient(properties.documents().mail());
    };
  }

  /** 주소가 비어 있으면 알리지 않는다. https가 아니면 기동을 멈춘다. 주소는 비밀이라 메시지에 적지 않는다. */
  @Bean
  OpsAlertClient opsAlertClient(TrupassProperties properties) {
    String url = properties.ops().webhookUrl().strip();
    if (url.isEmpty()) {
      return new DisabledOpsAlertClient();
    }
    if (!url.startsWith("https://")) {
      throw new IllegalStateException(
          "trupass.ops.webhook-url(TRUPASS_OPS_WEBHOOK_URL)은 https:// 주소여야 한다");
    }
    // 공통 builder에는 부른 주소를 로그에 남기는 인터셉터가 있다. 주소가 비밀이라 쓰지 않는다.
    return new WebhookOpsAlertClient(
        RestClient.builder()
            .baseUrl(url)
            .requestFactory(
                RestClientConfig.requestFactory(
                    properties.http().connectTimeout(), properties.http().readTimeout()))
            .build());
  }

  /** 보내는 주소가 비어 있으면 기동을 멈춘다. 메일이 모두 실패하는 것을 배포할 때 바로 드러나게 한다. */
  static SesMailClient sesMailClient(TrupassProperties.Documents.Mail mail) {
    if (mail.from().isBlank()) {
      throw new IllegalStateException(
          "trupass.clients.mail=ses 인데 trupass.documents.mail.from(TRUPASS_DOCUMENTS_MAIL_FROM)이"
              + " 비어 있다");
    }
    SesV2Client client =
        SesV2Client.builder()
            .region(Region.of(mail.region()))
            // 첨부까지 올리는 시간이다. 메일을 맡은 시간(DocumentMailStore.LEASE)보다 짧아야 한다.
            // SDK가 다시 보내면 같은 메일이 두 통 갈 수 있어 끈다. 다시 보내기는 발송 대기열이 한다.
            .overrideConfiguration(
                o -> o.apiCallTimeout(Duration.ofSeconds(30)).retryStrategy(r -> r.maxAttempts(1)))
            .build();
    return new SesMailClient(client, mail.from().strip());
  }

  /** 버킷이 비어 있으면 기동을 멈춘다. 감사 보관에 실패하면 결제 권한을 하나도 등록할 수 없어서, 배포할 때 바로 드러나게 한다. */
  static S3AuditClient s3AuditClient(TrupassProperties.Audit.S3 s3) {
    if (s3.bucket() == null || s3.bucket().isBlank()) {
      throw new IllegalStateException(
          "trupass.clients.audit=s3 인데 trupass.audit.s3.bucket(TRUPASS_AUDIT_S3_BUCKET)이 비어 있다");
    }
    S3Client client =
        S3Client.builder()
            .region(Region.of(s3.region()))
            // 결제 권한 등록 요청 안에서 부른다. 한 번에 3초, 재시도까지 10초를 넘기지 않는다.
            .overrideConfiguration(o ->
                o.apiCallAttemptTimeout(Duration.ofSeconds(3))
                    .apiCallTimeout(Duration.ofSeconds(10)))
            .build();
    return new S3AuditClient(client, s3.bucket().strip());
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

  /** 기본 공급사만 켜져 있으면 그 구현체를 그대로 쓰고, 추가 공급사가 켜져 있으면 함께 부르는 client로 감싼다. 앞이 기본 공급사다. */
  @Bean
  FlightSearchClient flightSearchClient(
      TrupassProperties properties,
      RestClient.Builder restClientBuilder,
      ObjectProvider<MyRealTripMcp> myRealTripMcp,
      ObjectProvider<SearchProviderCallRepository> providerCalls) {
    var search = properties.search();
    FlightSearchClient primary =
        switch (properties.clients().flightSearch()) {
          case DUFFEL ->
              new DuffelFlightSearchClient(
                  searchRestClient(
                      restClientBuilder,
                      properties,
                      search.duffel().baseUrl(),
                      search.readTimeout()),
                  search.duffel().accessToken());
        };
    List<FlightSearchClient> clients = new ArrayList<>(List.of(primary));
    if (search.kiwi().enabled()) {
      clients.add(
          new KiwiFlightSearchClient(
              searchRestClient(
                  restClientBuilder,
                  properties,
                  search.kiwi().baseUrl(),
                  search.kiwi().timeout())));
    }
    TrupassProperties.Ignav ignav = search.ignav();
    if (paidProviderOn("Ignav", ignav.enabled(), ignav.apiKey())) {
      IgnavFlightSearchClient client =
          new IgnavFlightSearchClient(
              searchRestClient(restClientBuilder, properties, ignav.baseUrl(), ignav.timeout()),
              ignav.apiKey(),
              search.krwRates().keySet());
      clients.add(
          new PaidFlightSearchClient(
              client,
              providerCalls.getObject(),
              PaidProviderPolicies.ignav(ignav),
              client::available));
    }
    myRealTripMcp.ifAvailable(mcp -> clients.add(new MyRealTripFlightSearchClient(mcp)));
    return clients.size() == 1 ? primary : new CompositeFlightSearchClient(clients);
  }

  /** 항공과 같은 방식으로 기본 공급사에 켜진 추가 공급사를 더한다. */
  @Bean
  StaySearchClient staySearchClient(
      TrupassProperties properties,
      RestClient.Builder restClientBuilder,
      ObjectProvider<MyRealTripMcp> myRealTripMcp,
      ObjectProvider<SearchProviderCallRepository> providerCalls,
      Clock clock) {
    var search = properties.search();
    StaySearchClient primary =
        switch (properties.clients().staySearch()) {
          case LITEAPI ->
              new LiteApiStaySearchClient(
                  searchRestClient(
                      restClientBuilder,
                      properties,
                      search.liteapi().baseUrl(),
                      search.readTimeout()),
                  search.liteapi().apiKey());
        };
    List<StaySearchClient> clients = new ArrayList<>(List.of(primary));
    myRealTripMcp.ifAvailable(mcp -> clients.add(new MyRealTripStaySearchClient(mcp)));
    TrupassProperties.SerpApi serp = search.serpapi();
    if (paidProviderOn("SerpApi", serp.enabled(), serp.apiKey())) {
      SerpApiStaySearchClient client =
          new SerpApiStaySearchClient(
              searchRestClient(restClientBuilder, properties, serp.baseUrl(), serp.timeout()),
              serp.apiKey(),
              clock);
      clients.add(
          new PaidStaySearchClient(
              client,
              providerCalls.getObject(),
              PaidProviderPolicies.serpApi(serp),
              client::available));
    }
    return clients.size() == 1 ? primary : new CompositeStaySearchClient(clients);
  }

  /** 숙소 위치 검색(Google Places). 키가 비어 있으면 {@code enabled()}가 false이고 부르지 않는다. */
  @Bean
  StayGeocodeClient stayGeocodeClient(
      TrupassProperties properties,
      RestClient.Builder restClientBuilder,
      ObjectProvider<SearchProviderCallRepository> providerCalls,
      Clock clock) {
    TrupassProperties.GooglePlaces places = properties.search().googlePlaces();
    GooglePlacesGeocodeClient client =
        new GooglePlacesGeocodeClient(
            searchRestClient(restClientBuilder, properties, places.baseUrl(), places.timeout()),
            places.apiKey(),
            clock);
    if (!client.enabled()) {
      log.info("Google Places api key is blank; stay geocoding off");
      return client;
    }
    return new PaidStayGeocodeClient(
        client,
        providerCalls.getObject(),
        PaidProviderPolicies.googlePlaces(places),
        client::available);
  }

  /** 마이리얼트립 MCP 연결. 항공과 숙소 검색이 이 객체 하나를 같이 써서 분당 호출 한도를 함께 센다. */
  @Bean
  @ConditionalOnBooleanProperty("trupass.search.myrealtrip.enabled")
  MyRealTripMcp myRealTripMcp(
      TrupassProperties properties, RestClient.Builder restClientBuilder, Clock clock) {
    var myrealtrip = properties.search().myrealtrip();
    return new MyRealTripMcp(
        searchRestClient(restClientBuilder, properties, myrealtrip.baseUrl(), myrealtrip.timeout()),
        myrealtrip.requestsPerMinute(),
        clock);
  }

  /** 실시간 환율 공급원. 앞이 먼저 물어볼 곳이다. 꺼져 있으면 비어 있고 고정 환율만 쓴다. */
  @Bean
  FxRateClients fxRateClients(TrupassProperties properties, RestClient.Builder restClientBuilder) {
    TrupassProperties.Fx fx = properties.search().fx();
    if (!fx.enabled()) {
      return new FxRateClients(List.of());
    }
    return new FxRateClients(
        List.of(
            new FrankfurterFxRateClient(
                searchRestClient(
                    restClientBuilder, properties, fx.frankfurterBaseUrl(), fx.timeout())),
            new OpenErApiFxRateClient(
                searchRestClient(restClientBuilder, properties, fx.erApiBaseUrl(), fx.timeout()))));
  }

  /** 외교부 여행경보 · 입국허가요건 목록. 키가 비어 있으면 {@code configured()}가 false이고 부르지 않는다. */
  @Bean
  TravelInfoClient travelInfoClient(
      TrupassProperties properties, RestClient.Builder restClientBuilder) {
    TrupassProperties.Mofa mofa = properties.search().mofa();
    return new MofaTravelInfoClient(
        searchRestClient(restClientBuilder, properties, mofa.baseUrl(), mofa.timeout()),
        mofa.serviceKey());
  }

  /** 유료 공급사를 켤지 정한다. 켰는데 키가 비어 있으면 WARN 한 줄을 남기고 빼서 애플리케이션은 그대로 뜬다. */
  static boolean paidProviderOn(String name, boolean enabled, String apiKey) {
    if (!enabled) {
      return false;
    }
    if (apiKey == null || apiKey.isBlank()) {
      log.warn("{} enabled but api key is blank; provider skipped", name);
      return false;
    }
    return true;
  }

  private static RestClient searchRestClient(
      RestClient.Builder builder,
      TrupassProperties properties,
      String baseUrl,
      Duration readTimeout) {
    return builder
        .clone()
        .baseUrl(baseUrl)
        .requestFactory(
            RestClientConfig.requestFactory(properties.http().connectTimeout(), readTimeout))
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

  /** 표시 전용 후기(카카오 블로그 검색). kakao면 같은 검색어의 결과를 서버 메모리에 두고 다시 쓴다({@link #reviewCacheTtl}). */
  @Bean
  ReviewLinkClient reviewLinkClient(
      TrupassProperties properties, RestClient.Builder restClientBuilder, Clock clock) {
    var places = properties.places();
    return switch (properties.clients().reviewLink()) {
      case MOCK -> new MockReviewLinkClient();
      case KAKAO -> {
        ReviewLinkClient kakao =
            new KakaoReviewLinkClient(
                restClient(
                    restClientBuilder, properties, places.kakao().baseUrl(), places.readTimeout()),
                places.kakao().restApiKey());
        Duration ttl = reviewCacheTtl(places);
        yield ttl.isPositive() ? new CachedReviewLinkClient(kakao, ttl, clock) : kakao;
      }
    };
  }

  /**
   * 장소 대표 사진(카카오 이미지 검색). 후기와 같은 설정({@code review-link})과 키를 쓰고, kakao면 후기처럼 결과를 서버 메모리에 둔다({@link
   * #reviewCacheTtl}).
   */
  @Bean
  PlaceImageClient placeImageClient(
      TrupassProperties properties, RestClient.Builder restClientBuilder, Clock clock) {
    var places = properties.places();
    return switch (properties.clients().reviewLink()) {
      case MOCK -> new MockPlaceImageClient();
      case KAKAO -> {
        PlaceImageClient kakao =
            new KakaoPlaceImageClient(
                restClient(
                    restClientBuilder, properties, places.kakao().baseUrl(), places.readTimeout()),
                places.kakao().restApiKey());
        Duration ttl = reviewCacheTtl(places);
        yield ttl.isPositive() ? new CachedPlaceImageClient(kakao, ttl, clock) : kakao;
      }
    };
  }

  /**
   * 후기 · 대표 사진 검색 결과와 후기 원문 대표 이미지 주소를 서버 메모리에 두는 시간({@code review-cache-ttl} 그대로, 기본 48시간). 0 이하면
   * 두지 않는다.
   *
   * <p>{@code review-ttl}로 줄이지 않는다. 저장한 후기를 {@code review-ttl}(24시간) 뒤 다시 찾을 때도 메모리에 남아 있으면 검색 API를
   * 다시 부르지 않으므로, 화면의 후기 · 사진은 최대 {@code review-ttl + review-cache-ttl} 전 결과일 수 있다.
   */
  private static Duration reviewCacheTtl(TrupassProperties.Places places) {
    Duration ttl = places.reviewCacheTtl();
    return ttl == null ? Duration.ZERO : ttl;
  }

  /**
   * 장소 사진(Google Places). 이미지 검색으로 사진을 못 찾은 장소에만 쓴다. 숙소 위치 검색과 같은 키 · 주소를 쓴다. 키가 비어 있거나 꺼져 있거나 월
   * 한도가 0 이하면 {@code enabled()}가 false이고 부르지 않는다(저장소도 찾지 않는다).
   */
  @Bean
  PlaceMapPhotoClient placeMapPhotoClient(
      TrupassProperties properties,
      RestClient.Builder restClientBuilder,
      ObjectProvider<SearchProviderCallRepository> providerCalls,
      Clock clock) {
    TrupassProperties.GooglePlaces places = properties.search().googlePlaces();
    TrupassProperties.GooglePhoto photo = properties.places().googlePhoto();
    boolean keyed = places.apiKey() != null && !places.apiKey().isBlank();
    boolean on = keyed && photo.enabled() && photo.monthlyLimit() > 0;
    GooglePlacePhotoClient client =
        new GooglePlacePhotoClient(
            searchRestClient(restClientBuilder, properties, places.baseUrl(), photo.timeout()),
            on ? places.apiKey() : "",
            clock);
    if (!on) {
      log.info(
          "Google place photos off ({})",
          !keyed ? "api key is blank" : !photo.enabled() ? "disabled" : "monthly limit is 0");
      return client;
    }
    return new PaidPlaceMapPhotoClient(
        client,
        providerCalls.getObject(),
        PaidProviderPolicies.googlePlaceIds(photo),
        PaidProviderPolicies.googlePlacePhotos(photo),
        client::available,
        clock);
  }

  /** 추천 장소의 Google 평점. 키가 없거나 꺼 두었으면 비워 둔다. 장소 ID는 사진과 같은 캐시에서 찾는다. */
  @Bean
  PlaceRatingClient placeRatingClient(
      TrupassProperties properties,
      RestClient.Builder restClientBuilder,
      ObjectProvider<SearchProviderCallRepository> providerCalls,
      Clock clock) {
    TrupassProperties.GooglePlaces places = properties.search().googlePlaces();
    TrupassProperties.GoogleMapInfo info = properties.places().googleMapInfo();
    if (isBlank(places.apiKey()) || !info.ratingEnabled() || info.ratingMonthlyLimit() <= 0) {
      return new DisabledPlaceMapInfo();
    }
    RestClient restClient =
        searchRestClient(restClientBuilder, properties, places.baseUrl(), info.timeout());
    GooglePlacePhotoClient search = new GooglePlacePhotoClient(restClient, places.apiKey(), clock);
    TrupassProperties.GooglePhoto photo = properties.places().googlePhoto();
    return new GooglePlaceRatingClient(
        new PaidPlaceMapPhotoClient(
            search,
            providerCalls.getObject(),
            PaidProviderPolicies.googlePlaceIds(photo),
            PaidProviderPolicies.googlePlacePhotos(photo),
            search::available,
            clock),
        restClient,
        places.apiKey(),
        providerCalls.getObject(),
        PaidProviderPolicies.googlePlaceRatings(info),
        clock);
  }

  /** 숙소에서 추천 장소까지의 도보 경로(Google Routes API). 키가 없거나 꺼 두었으면 비워 둔다. */
  @Bean
  WalkRouteClient walkRouteClient(
      TrupassProperties properties,
      RestClient.Builder restClientBuilder,
      ObjectProvider<SearchProviderCallRepository> providerCalls,
      Clock clock) {
    String apiKey = properties.search().googlePlaces().apiKey();
    TrupassProperties.GoogleMapInfo info = properties.places().googleMapInfo();
    if (isBlank(apiKey) || !info.walkEnabled() || info.walkMonthlyLimit() <= 0) {
      return new DisabledPlaceMapInfo();
    }
    return new GoogleWalkRouteClient(
        searchRestClient(restClientBuilder, properties, info.routesBaseUrl(), info.timeout()),
        apiKey,
        providerCalls.getObject(),
        PaidProviderPolicies.googleWalkRoutes(info),
        clock);
  }

  private static boolean isBlank(String value) {
    return value == null || value.isBlank();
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

  /** 후기 원문의 대표 이미지({@code og:image}). 같은 주소의 결과는 서버 메모리에 두고 다시 쓴다({@link #reviewCacheTtl}). */
  @Bean
  LinkPreviewClient linkPreviewClient(
      TrupassProperties properties, RestClient.Builder restClientBuilder, Clock clock) {
    var linkPreview = properties.places().linkPreview();
    // 연결 직전 DNS 결과를 검사하는 전용 요청 팩토리(SSRF·DNS 재바인딩 방어). 리다이렉트는 client가 직접 따라가며 다시 검사한다.
    RestClient restClient =
        restClientBuilder
            .clone()
            .requestFactory(
                OpenGraphLinkPreviewClient.requestFactory(
                    properties.http().connectTimeout(), linkPreview.readTimeout()))
            .build();
    LinkPreviewClient openGraph =
        new OpenGraphLinkPreviewClient(
            restClient, linkPreview.maxBytes(), OpenGraphLinkPreviewClient.publicHostsOnly());
    Duration ttl = reviewCacheTtl(properties.places());
    return ttl.isPositive() ? new CachedLinkPreviewClient(openGraph, ttl, clock) : openGraph;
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

  /**
   * 패스키 Relying Party 설정을 한 번 풀어 둔다. 설정이 없거나 틀려도 서버는 뜬다. 그때는 패스키 API와 민감 동작이 {@code PASSKEY503_2}로
   * 닫힌다.
   */
  @Bean
  PasskeyRelyingParty passkeyRelyingParty(TrupassProperties properties) {
    PasskeyRelyingParty relyingParty =
        PasskeyRelyingParty.resolve(properties.passkey(), properties.cors().origins());
    if (relyingParty.isConfigured()) {
      log.info("패스키 설정 확인 rpId={}, origins={}", relyingParty.rpId(), relyingParty.origins());
    } else {
      log.error(
          "패스키 설정이 없거나 잘못됐다. 패스키 API 와 민감 동작(탈퇴 · 결제수단 변경)을 닫는다(PASSKEY503_2). 이유: {}",
          relyingParty.problems());
    }
    return relyingParty;
  }

  @Bean
  WebAuthnVerifier webAuthnVerifier(PasskeyRelyingParty relyingParty) {
    return new Webauthn4jVerifier(relyingParty);
  }
}
