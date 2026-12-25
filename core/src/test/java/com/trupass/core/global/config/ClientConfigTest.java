package com.trupass.core.global.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.trupass.core.domain.document.client.MailClient;
import com.trupass.core.domain.document.client.mock.MockMailClient;
import com.trupass.core.domain.document.client.ses.SesMailClient;
import com.trupass.core.domain.mandate.client.AuditClient;
import com.trupass.core.domain.mandate.client.localfile.LocalFileAuditClient;
import com.trupass.core.domain.mandate.client.s3.S3AuditClient;
import com.trupass.core.domain.merchant.client.MerchantClient;
import com.trupass.core.domain.merchant.client.mock.MockMerchantClient;
import com.trupass.core.domain.merchant.client.supplier.SupplierMerchantClient;
import com.trupass.core.domain.merchant.entity.enums.OfferCategory;
import com.trupass.core.domain.ops.client.OpsAlertClient;
import com.trupass.core.domain.ops.client.webhook.WebhookOpsAlertClient;
import com.trupass.core.domain.payment.client.PaymentClient;
import com.trupass.core.domain.payment.client.mock.MockPgClient;
import com.trupass.core.domain.payment.client.toss.TossPaymentClient;
import com.trupass.core.domain.place.client.LinkPreviewClient;
import com.trupass.core.domain.place.client.PlaceImageClient;
import com.trupass.core.domain.place.client.PlaceMapPhotoClient;
import com.trupass.core.domain.place.client.PlaceSelectionClient;
import com.trupass.core.domain.place.client.ReviewLinkClient;
import com.trupass.core.domain.place.client.agent.AgentPlaceSelectionClient;
import com.trupass.core.domain.place.client.google.GooglePlacePhotoClient;
import com.trupass.core.domain.place.client.google.PaidPlaceMapPhotoClient;
import com.trupass.core.domain.place.client.kakao.KakaoPlaceImageClient;
import com.trupass.core.domain.place.client.kakao.KakaoReviewLinkClient;
import com.trupass.core.domain.place.client.memory.CachedLinkPreviewClient;
import com.trupass.core.domain.place.client.memory.CachedPlaceImageClient;
import com.trupass.core.domain.place.client.memory.CachedReviewLinkClient;
import com.trupass.core.domain.place.client.mock.MockPlaceImageClient;
import com.trupass.core.domain.place.client.mock.MockPlaceSelectionClient;
import com.trupass.core.domain.place.client.mock.MockReviewLinkClient;
import com.trupass.core.domain.place.client.opengraph.OpenGraphLinkPreviewClient;
import com.trupass.core.domain.search.client.FlightSearchClient;
import com.trupass.core.domain.search.client.FxRateClient;
import com.trupass.core.domain.search.client.FxRateClients;
import com.trupass.core.domain.search.client.StaySearchClient;
import com.trupass.core.domain.search.client.TravelInfoClient;
import com.trupass.core.domain.search.client.composite.CompositeFlightSearchClient;
import com.trupass.core.domain.search.client.composite.CompositeStaySearchClient;
import com.trupass.core.domain.search.client.dto.SearchClientReqDTO;
import com.trupass.core.domain.search.client.duffel.DuffelFlightSearchClient;
import com.trupass.core.domain.search.client.liteapi.LiteApiStaySearchClient;
import com.trupass.core.domain.search.client.myrealtrip.MyRealTripMcp;
import com.trupass.core.domain.search.repository.SearchProviderCallRepository;
import com.trupass.core.domain.search.service.KrwConverter;
import com.trupass.core.domain.trip.client.AgentClient;
import com.trupass.core.domain.trip.client.http.HttpAgentClient;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.bind.PropertySourcesPlaceholdersResolver;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.web.client.RestClient;

class ClientConfigTest {

  @Configuration(proxyBeanMethods = false)
  @EnableConfigurationProperties(TrupassProperties.class)
  static class PropertiesConfig {}

  private final ApplicationContextRunner runner =
      new ApplicationContextRunner()
          .withUserConfiguration(PropertiesConfig.class, ClockConfig.class, ClientConfig.class)
          // 실제 앱처럼 "2m" 같은 @Value를 Duration으로 바꾼다.
          .withInitializer(context ->
              context
                  .getBeanFactory()
                  .setConversionService(ApplicationConversionService.getSharedInstance()))
          .withBean(RestClient.Builder.class, RestClient::builder)
          .withBean(KrwConverter.class, () -> mock(KrwConverter.class));

  @Test
  void 기본값은_Mock_구현체다() {
    runner.run(context -> {
      assertThat(context.getBean(MerchantClient.class)).isInstanceOf(MockMerchantClient.class);
      assertThat(context.getBean(PaymentClient.class)).isInstanceOf(MockPgClient.class);
      assertThat(context.getBean(AuditClient.class)).isInstanceOf(LocalFileAuditClient.class);
      // 검색은 추가 공급사가 꺼져 있어 기본 공급사 하나씩이다. 키가 비어 있어도 뜬다(부를 때 SEARCH_NOT_CONFIGURED).
      assertThat(context.getBean(FlightSearchClient.class))
          .isInstanceOf(DuffelFlightSearchClient.class);
      assertThat(context.getBean(StaySearchClient.class))
          .isInstanceOf(LiteApiStaySearchClient.class);
      assertThat(context.getBean(AgentClient.class)).isInstanceOf(HttpAgentClient.class);
      // 장소 추천의 AI 선정은 검색 추천과 같은 agent를 부른다
      assertThat(context.getBean(PlaceSelectionClient.class))
          .isInstanceOf(AgentPlaceSelectionClient.class);
      assertThat(context).doesNotHaveBean(MyRealTripMcp.class);
    });
  }

  @Test
  void 운영_알림은_웹훅_주소를_넣어야_켜지고_https가_아니면_뜨지_않는다() {
    runner.run(context -> assertThat(context.getBean(OpsAlertClient.class).enabled()).isFalse());
    runner
        .withPropertyValues("trupass.ops.webhook-url=https://hooks.example.com/secret")
        .run(context ->
            assertThat(context.getBean(OpsAlertClient.class))
                .isInstanceOf(WebhookOpsAlertClient.class));
    runner
        .withPropertyValues("trupass.ops.webhook-url=http://hooks.example.com/secret")
        .run(context ->
            assertThat(context.getStartupFailure())
                .rootCause()
                .hasMessageContaining("TRUPASS_OPS_WEBHOOK_URL")
                .hasMessageNotContaining("secret"));
  }

  @Test
  void 장소_AI_선정을_끄면_mock이다() {
    runner
        .withPropertyValues("trupass.clients.place-selection=mock")
        .run(context -> {
          PlaceSelectionClient client = context.getBean(PlaceSelectionClient.class);
          assertThat(client).isInstanceOf(MockPlaceSelectionClient.class);
          assertThat(client.enabled()).isFalse();
        });
  }

  @Test
  void 추가_공급사를_켜면_기본_공급사와_함께_부른다() {
    runner
        .withPropertyValues(
            "trupass.search.kiwi.enabled=true", "trupass.search.myrealtrip.enabled=true")
        .run(context -> {
          FlightSearchClient flights = context.getBean(FlightSearchClient.class);
          StaySearchClient stays = context.getBean(StaySearchClient.class);
          assertThat(flights).isInstanceOf(CompositeFlightSearchClient.class);
          assertThat(flights.providerNames()).containsExactly("Duffel(테스트)", "Kiwi.com", "마이리얼트립");
          assertThat(stays).isInstanceOf(CompositeStaySearchClient.class);
          assertThat(stays.providerNames()).containsExactly("LiteAPI(샌드박스)", "마이리얼트립");
          // 항공과 숙소가 분당 호출 한도를 함께 세도록 MCP 연결은 하나만 만든다.
          assertThat(context).hasSingleBean(MyRealTripMcp.class);
        });
  }

  @Test
  void 환율_공급원은_기본으로_꺼져_있다() {
    runner.run(context -> assertThat(context.getBean(FxRateClients.class).inOrder()).isEmpty());
  }

  @Test
  void 환율을_켜면_Frankfurter_다음_ExchangeRate_API를_쓴다() {
    runner
        .withPropertyValues("trupass.search.fx.enabled=true")
        .run(context ->
            assertThat(context.getBean(FxRateClients.class).inOrder())
                .extracting(FxRateClient::source)
                .containsExactly("FRANKFURTER", "EXCHANGERATE_API"));
  }

  @Test
  void Kiwi만_켜면_항공에만_더한다() {
    runner
        .withPropertyValues("trupass.search.kiwi.enabled=true")
        .run(context -> {
          assertThat(context.getBean(FlightSearchClient.class).providerNames())
              .containsExactly("Duffel(테스트)", "Kiwi.com");
          assertThat(context.getBean(StaySearchClient.class))
              .isInstanceOf(LiteApiStaySearchClient.class);
          assertThat(context).doesNotHaveBean(MyRealTripMcp.class);
        });
  }

  @Test
  void 감사_보관소를_s3로_골랐는데_버킷이_비어_있으면_뜨지_않는다() {
    runner
        .withPropertyValues("trupass.clients.audit=s3")
        .run(context ->
            assertThat(context)
                .getFailure()
                .rootCause()
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("TRUPASS_AUDIT_S3_BUCKET"));
  }

  @Test
  void 메일을_ses로_골랐는데_보내는_주소가_비어_있으면_뜨지_않는다() {
    runner
        .withPropertyValues("trupass.clients.mail=ses")
        .run(context ->
            assertThat(context)
                .getFailure()
                .rootCause()
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("TRUPASS_DOCUMENTS_MAIL_FROM"));
  }

  @Test
  void 메일은_기본이_mock이고_설정하면_ses로_바뀐다() {
    runner.run(context ->
        assertThat(context.getBean(MailClient.class)).isInstanceOf(MockMailClient.class));
    runner
        .withPropertyValues(
            "trupass.clients.mail=ses", "trupass.documents.mail.from=no-reply@example.com")
        .run(context ->
            assertThat(context.getBean(MailClient.class)).isInstanceOf(SesMailClient.class));
  }

  @Test
  void 설정_한_줄로_실제_구현체로_바뀐다() {
    runner
        .withPropertyValues(
            "trupass.clients.merchant=supplier",
            "trupass.search.duffel.access-token=duffel_test_x",
            "trupass.search.liteapi.api-key=sand_x",
            "trupass.supplier.contact-email=booking@example.com",
            "trupass.supplier.contact-phone=+821000000000",
            "trupass.checkout.lease=7m",
            "trupass.clients.payment=toss",
            "trupass.clients.audit=s3",
            "trupass.audit.s3.bucket=trupass-audit-test")
        .run(context -> {
          MerchantClient merchant = context.getBean(MerchantClient.class);
          assertThat(merchant).isInstanceOf(SupplierMerchantClient.class);
          assertThat(merchant.merchantFor(OfferCategory.FLIGHT)).isEqualTo("DUFFEL");
          assertThat(merchant.merchantFor(OfferCategory.STAY)).isEqualTo("LITEAPI");
          assertThat(context.getBean(PaymentClient.class)).isInstanceOf(TossPaymentClient.class);
          assertThat(context.getBean(AuditClient.class)).isInstanceOf(S3AuditClient.class);
        });
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "trupass.search.duffel.access-token=",
        "trupass.search.duffel.access-token=duffel_live_x",
        "trupass.search.liteapi.api-key=",
        "trupass.search.liteapi.api-key=prod_x",
        "trupass.supplier.contact-email=",
        "trupass.supplier.contact-phone=010-0000-0000",
        // 예약 응답을 기다리는 사이 다른 실행자가 주문을 넘겨받을 수 있다
        "trupass.checkout.lease=2m"
      })
  void 실제_판매자_설정이_모자라면_애플리케이션이_뜨지_않는다(String missing) {
    runner
        .withPropertyValues(
            "trupass.clients.merchant=supplier",
            "trupass.search.duffel.access-token=duffel_test_x",
            "trupass.search.liteapi.api-key=sand_x",
            "trupass.supplier.contact-email=booking@example.com",
            "trupass.supplier.contact-phone=+821000000000",
            "trupass.checkout.lease=7m")
        .withPropertyValues(missing)
        .run(context -> assertThat(context).hasFailed());
  }

  @Test
  void 오타가_있으면_애플리케이션이_뜨지_않는다() {
    runner
        .withPropertyValues("trupass.clients.payment=tosss")
        .run(context -> assertThat(context).hasFailed());
  }

  @Test
  void 검색에_운영_키를_넣으면_애플리케이션이_뜨지_않는다() {
    runner
        .withPropertyValues("trupass.search.duffel.access-token=duffel_live_x")
        .run(context -> assertThat(context).hasFailed());
    runner
        .withPropertyValues("trupass.search.liteapi.api-key=prod_x")
        .run(context -> assertThat(context).hasFailed());
  }

  @Test
  void Ignav를_켜고_키가_있으면_Kiwi_다음_마이리얼트립_앞에_더한다() {
    SearchProviderCallRepository repo = mock(SearchProviderCallRepository.class);
    runner
        .withBean(SearchProviderCallRepository.class, () -> repo)
        .withPropertyValues(
            "trupass.search.kiwi.enabled=true",
            "trupass.search.myrealtrip.enabled=true",
            "trupass.search.ignav.enabled=true",
            "trupass.search.ignav.api-key=test-key")
        .run(context ->
            assertThat(context.getBean(FlightSearchClient.class).providerNames())
                .containsExactly("Duffel(테스트)", "Kiwi.com", "Ignav", "마이리얼트립"));

    // 정책은 Ignav만 켠 구성에서 확인한다. Kiwi·마이리얼트립까지 켜 두면 검색이 외부로 나간다.
    // Duffel은 키가 없어 부르지 않고(SEARCH_NOT_CONFIGURED), Ignav는 저장소(mock)가 한도를 주지 않아 부르지 않는다.
    runner
        .withBean(SearchProviderCallRepository.class, () -> repo)
        .withPropertyValues(
            "trupass.search.ignav.enabled=true",
            "trupass.search.ignav.api-key=test-key",
            "trupass.search.ignav.base-url=https://ignav.test/api")
        .run(context -> {
          FlightSearchClient flights = context.getBean(FlightSearchClient.class);
          assertThat(flights.providerNames()).containsExactly("Duffel(테스트)", "Ignav");
          // 기본 공급사(Duffel)가 실패하고 Ignav도 비어 있어 Duffel의 예외가 그대로 나온다. Ignav가 한도를 물었는지만 본다.
          assertThatThrownBy(() ->
                  flights.search(
                      new SearchClientReqDTO.Flight(
                          "SEL",
                          "TYO",
                          LocalDate.of(2026, 12, 30),
                          LocalDate.of(2027, 1, 6),
                          1,
                          null,
                          null,
                          1,
                          true)))
              .isInstanceOf(GeneralException.class);
        });

    ArgumentCaptor<SearchProviderCallRepository.Policy> policy =
        ArgumentCaptor.forClass(SearchProviderCallRepository.Policy.class);
    verify(repo).reserve(policy.capture());
    assertThat(policy.getValue())
        .isEqualTo(
            new SearchProviderCallRepository.Policy(
                "ignav", Duration.ofHours(6), 800, Integer.MAX_VALUE, 60, Integer.MAX_VALUE));
    verify(repo, atLeastOnce()).find(any(), any());
  }

  @Test
  void Ignav를_켜도_키가_없으면_더하지_않는다() {
    runner
        .withPropertyValues(
            "trupass.search.kiwi.enabled=true",
            "trupass.search.myrealtrip.enabled=true",
            "trupass.search.ignav.enabled=true")
        .run(context -> {
          assertThat(context).hasNotFailed();
          assertThat(context.getBean(FlightSearchClient.class).providerNames())
              .containsExactly("Duffel(테스트)", "Kiwi.com", "마이리얼트립");
        });
  }

  @Test
  void SerpApi를_켜고_키가_있으면_숙소_검색에_더한다() {
    SearchProviderCallRepository repo = mock(SearchProviderCallRepository.class);
    runner
        .withBean(SearchProviderCallRepository.class, () -> repo)
        .withPropertyValues(
            "trupass.search.serpapi.enabled=true", "trupass.search.serpapi.api-key=test-key")
        .run(context -> {
          StaySearchClient stays = context.getBean(StaySearchClient.class);
          assertThat(stays).isInstanceOf(CompositeStaySearchClient.class);
          assertThat(stays.providerNames())
              .containsExactly("LiteAPI(샌드박스)", "Google Hotels(SerpApi)");
          // 항공은 그대로 Duffel 하나다
          assertThat(context.getBean(FlightSearchClient.class))
              .isInstanceOf(DuffelFlightSearchClient.class);
        });
    runner
        .withBean(SearchProviderCallRepository.class, () -> repo)
        .withPropertyValues(
            "trupass.search.myrealtrip.enabled=true",
            "trupass.search.serpapi.enabled=true",
            "trupass.search.serpapi.api-key=test-key")
        .run(context ->
            assertThat(context.getBean(StaySearchClient.class).providerNames())
                .containsExactly("LiteAPI(샌드박스)", "마이리얼트립", "Google Hotels(SerpApi)"));

    // 정책은 SerpApi만 켠 구성에서 확인한다. LiteAPI는 키가 없어 부르지 않고(SEARCH_NOT_CONFIGURED),
    // SerpApi는 저장소(mock)가 한도를 주지 않아 부르지 않는다.
    runner
        .withBean(SearchProviderCallRepository.class, () -> repo)
        .withPropertyValues(
            "trupass.search.serpapi.enabled=true",
            "trupass.search.serpapi.api-key=test-key",
            "trupass.search.serpapi.base-url=https://serpapi.test")
        .run(context -> {
          StaySearchClient stays = context.getBean(StaySearchClient.class);
          assertThatThrownBy(() ->
                  stays.search(
                      new SearchClientReqDTO.Stay(
                          "Tokyo",
                          "JP",
                          LocalDate.of(2026, 12, 30),
                          LocalDate.of(2027, 1, 2),
                          1,
                          null,
                          20,
                          true)))
              .isInstanceOf(GeneralException.class);
        });

    ArgumentCaptor<SearchProviderCallRepository.Policy> policy =
        ArgumentCaptor.forClass(SearchProviderCallRepository.Policy.class);
    verify(repo).reserve(policy.capture());
    assertThat(policy.getValue())
        .isEqualTo(
            new SearchProviderCallRepository.Policy(
                "serpapi", Duration.ofHours(12), Integer.MAX_VALUE, 200, 30, 15));
  }

  @Test
  void SerpApi를_켜도_키가_없으면_더하지_않는다() {
    runner
        .withPropertyValues(
            "trupass.search.myrealtrip.enabled=true", "trupass.search.serpapi.enabled=true")
        .run(context -> {
          assertThat(context).hasNotFailed();
          assertThat(context.getBean(StaySearchClient.class).providerNames())
              .containsExactly("LiteAPI(샌드박스)", "마이리얼트립");
        });
  }

  @Test
  void 유료_공급사를_켰는데_저장소가_없으면_뜨지_않는다() {
    runner
        .withPropertyValues(
            "trupass.search.ignav.enabled=true", "trupass.search.ignav.api-key=test-key")
        .run(context -> assertThat(context.getStartupFailure()).isNotNull());
  }

  @Test
  void 장소_사진은_Google_Places_키가_없으면_저장소_없이도_뜨고_꺼져_있다() {
    runner.run(context -> {
      assertThat(context).hasNotFailed();
      PlaceMapPhotoClient client = context.getBean(PlaceMapPhotoClient.class);
      assertThat(client).isInstanceOf(GooglePlacePhotoClient.class);
      assertThat(client.enabled()).isFalse();
    });
  }

  @Test
  void 장소_사진을_끄거나_월_한도가_0이면_키가_있어도_꺼져_있다() {
    SearchProviderCallRepository repo = mock(SearchProviderCallRepository.class);
    runner
        .withBean(SearchProviderCallRepository.class, () -> repo)
        .withPropertyValues(
            "trupass.search.google-places.api-key=test-key",
            "trupass.places.google-photo.enabled=false")
        .run(context -> {
          PlaceMapPhotoClient client = context.getBean(PlaceMapPhotoClient.class);
          assertThat(client).isInstanceOf(GooglePlacePhotoClient.class);
          assertThat(client.enabled()).isFalse();
        });
    runner
        .withBean(SearchProviderCallRepository.class, () -> repo)
        .withPropertyValues(
            "trupass.search.google-places.api-key=test-key",
            "trupass.places.google-photo.monthly-limit=0")
        .run(context -> assertThat(context.getBean(PlaceMapPhotoClient.class).enabled()).isFalse());
  }

  @Test
  void 장소_사진은_키가_있으면_장소_ID_캐시와_사진_월_한도로_감싼다() {
    SearchProviderCallRepository repo = mock(SearchProviderCallRepository.class);
    runner
        .withBean(SearchProviderCallRepository.class, () -> repo)
        .withPropertyValues(
            "trupass.search.google-places.api-key=test-key",
            "trupass.search.google-places.base-url=https://places.test")
        .run(context -> {
          PlaceMapPhotoClient client = context.getBean(PlaceMapPhotoClient.class);
          assertThat(client).isInstanceOf(PaidPlaceMapPhotoClient.class);
          assertThat(client.enabled()).isTrue();
          // 저장소(mock)가 한도를 주지 않아 둘 다 공급사를 부르지 않고 던진다. 어떤 정책으로 물었는지만 본다.
          assertThatThrownBy(() -> client.placeId("国立西洋美術館", 35.7154, 139.7758))
              .isInstanceOf(GeneralException.class);
          assertThatThrownBy(() -> client.photoUri("places/ChIJtest/photos/AbCd", 480))
              .isInstanceOf(GeneralException.class);
        });

    ArgumentCaptor<SearchProviderCallRepository.Policy> policy =
        ArgumentCaptor.forClass(SearchProviderCallRepository.Policy.class);
    verify(repo, org.mockito.Mockito.times(2)).reserve(policy.capture());
    assertThat(policy.getAllValues())
        .containsExactly(
            new SearchProviderCallRepository.Policy(
                "google_place_ids",
                Duration.ofDays(30),
                Integer.MAX_VALUE,
                Integer.MAX_VALUE,
                Integer.MAX_VALUE,
                Integer.MAX_VALUE),
            new SearchProviderCallRepository.Policy(
                "google_place_photos",
                Duration.ofDays(1),
                Integer.MAX_VALUE,
                900,
                100,
                Integer.MAX_VALUE));
  }

  @Test
  void 장소_사진을_켰는데_저장소가_없으면_뜨지_않는다() {
    // 같은 키를 쓰는 숙소 위치 검색 bean도 저장소가 없으면 실패한다. 컨텍스트 실패만 보면 어느 bean 때문인지 알 수 없어 이 bean만 따로 만든다.
    new ApplicationContextRunner()
        .withUserConfiguration(PropertiesConfig.class, ClockConfig.class)
        .withPropertyValues("trupass.search.google-places.api-key=test-key")
        .run(context -> {
          assertThat(context).doesNotHaveBean(SearchProviderCallRepository.class);
          assertThatThrownBy(() ->
                  new ClientConfig()
                      .placeMapPhotoClient(
                          context.getBean(TrupassProperties.class),
                          RestClient.builder(),
                          context.getBeanProvider(SearchProviderCallRepository.class),
                          context.getBean(Clock.class)))
              .isInstanceOf(NoSuchBeanDefinitionException.class);
        });
  }

  @Test
  void 장소_사진을_껐으면_키가_있어도_저장소를_찾지_않는다() {
    new ApplicationContextRunner()
        .withUserConfiguration(PropertiesConfig.class, ClockConfig.class)
        .withPropertyValues(
            "trupass.search.google-places.api-key=test-key",
            "trupass.places.google-photo.enabled=false")
        .run(context -> {
          PlaceMapPhotoClient client =
              new ClientConfig()
                  .placeMapPhotoClient(
                      context.getBean(TrupassProperties.class),
                      RestClient.builder(),
                      context.getBeanProvider(SearchProviderCallRepository.class),
                      context.getBean(Clock.class));
          assertThat(client).isInstanceOf(GooglePlacePhotoClient.class);
          assertThat(client.enabled()).isFalse();
        });
  }

  @Test
  void 장소_사진_한도는_월과_일을_함께_걸고_일_한도가_0_이하면_두지_않는다() {
    new ApplicationContextRunner()
        .withUserConfiguration(PropertiesConfig.class, ClockConfig.class)
        .run(context -> {
          SearchProviderCallRepository.Policy policy =
              PaidProviderPolicies.googlePlacePhotos(
                  context.getBean(TrupassProperties.class).places().googlePhoto());
          assertThat(policy.provider()).isEqualTo("google_place_photos");
          assertThat(policy.monthlyLimit()).isEqualTo(900);
          assertThat(policy.dailyLimit()).isEqualTo(100);
        });
    new ApplicationContextRunner()
        .withUserConfiguration(PropertiesConfig.class, ClockConfig.class)
        .withPropertyValues("trupass.places.google-photo.daily-limit=0")
        .run(context ->
            assertThat(
                    PaidProviderPolicies.googlePlacePhotos(
                            context.getBean(TrupassProperties.class).places().googlePhoto())
                        .dailyLimit())
                .isEqualTo(Integer.MAX_VALUE));
  }

  @Test
  void 후기와_대표_사진_검색은_kakao면_기본_48시간_메모리에_두는_client로_감싼다() {
    runner
        .withPropertyValues("trupass.clients.review-link=kakao")
        .run(context -> {
          assertThat(context).hasNotFailed();
          assertThat(context.getBean(TrupassProperties.class).places().reviewCacheTtl())
              .isEqualTo(Duration.ofHours(48));
          assertThat(context.getBean(ReviewLinkClient.class))
              .isInstanceOf(CachedReviewLinkClient.class)
              .extracting("ttl")
              .isEqualTo(Duration.ofHours(48));
          assertThat(context.getBean(PlaceImageClient.class))
              .isInstanceOf(CachedPlaceImageClient.class)
              .extracting("ttl")
              .isEqualTo(Duration.ofHours(48));
          assertThat(context.getBean(LinkPreviewClient.class))
              .isInstanceOf(CachedLinkPreviewClient.class)
              .extracting("ttl")
              .isEqualTo(Duration.ofHours(48));
        });
  }

  @Test
  void review_cache_ttl이_0이면_감싸지_않는다() {
    runner
        .withPropertyValues(
            "trupass.clients.review-link=kakao", "trupass.places.review-cache-ttl=0")
        .run(context -> {
          assertThat(context).hasNotFailed();
          assertThat(context.getBean(ReviewLinkClient.class))
              .isInstanceOf(KakaoReviewLinkClient.class);
          assertThat(context.getBean(PlaceImageClient.class))
              .isInstanceOf(KakaoPlaceImageClient.class);
          assertThat(context.getBean(LinkPreviewClient.class))
              .isInstanceOf(OpenGraphLinkPreviewClient.class);
        });
  }

  @Test
  void 후기와_대표_사진_검색이_mock이면_감싸지_않는다() {
    // 기본값이 mock이다. 원문 대표 이미지는 review-link와 상관없이 감싼다.
    runner.run(context -> {
      assertThat(context.getBean(ReviewLinkClient.class)).isInstanceOf(MockReviewLinkClient.class);
      assertThat(context.getBean(PlaceImageClient.class)).isInstanceOf(MockPlaceImageClient.class);
      assertThat(context.getBean(LinkPreviewClient.class))
          .isInstanceOf(CachedLinkPreviewClient.class);
    });
  }

  @Test
  void 메모리에_두는_시간은_review_ttl보다_길어도_review_cache_ttl_그대로다() {
    runner
        .withPropertyValues(
            "trupass.clients.review-link=kakao",
            "trupass.places.review-cache-ttl=72h",
            "trupass.places.review-ttl=24h")
        .run(context -> {
          assertThat(context).hasNotFailed();
          assertThat(context.getBean(ReviewLinkClient.class))
              .extracting("ttl")
              .isEqualTo(Duration.ofHours(72));
          assertThat(context.getBean(PlaceImageClient.class))
              .extracting("ttl")
              .isEqualTo(Duration.ofHours(72));
          assertThat(context.getBean(LinkPreviewClient.class))
              .extracting("ttl")
              .isEqualTo(Duration.ofHours(72));
        });
  }

  @Test
  void review_ttl이_0이어도_review_cache_ttl이_양수면_감싼다() {
    // review-ttl은 저장한 후기를 다시 찾는 주기일 뿐, 메모리에 두는 것을 켜고 끄지 않는다.
    runner
        .withPropertyValues(
            "trupass.clients.review-link=kakao",
            "trupass.places.review-ttl=0",
            "trupass.places.review-cache-ttl=1h")
        .run(context -> {
          assertThat(context).hasNotFailed();
          assertThat(context.getBean(ReviewLinkClient.class))
              .isInstanceOf(CachedReviewLinkClient.class)
              .extracting("ttl")
              .isEqualTo(Duration.ofHours(1));
          assertThat(context.getBean(PlaceImageClient.class))
              .isInstanceOf(CachedPlaceImageClient.class)
              .extracting("ttl")
              .isEqualTo(Duration.ofHours(1));
          assertThat(context.getBean(LinkPreviewClient.class))
              .isInstanceOf(CachedLinkPreviewClient.class)
              .extracting("ttl")
              .isEqualTo(Duration.ofHours(1));
        });
  }

  @Test
  void application_yml의_review_cache_ttl은_기본_48시간이고_환경_변수로_바꾼다() throws IOException {
    assertThat(reviewCacheTtlInYml(Map.of())).isEqualTo(Duration.ofHours(48));
    assertThat(reviewCacheTtlInYml(Map.of("TRUPASS_PLACES_REVIEW_CACHE_TTL", "72h")))
        .isEqualTo(Duration.ofHours(72));
    assertThat(reviewCacheTtlInYml(Map.of("TRUPASS_PLACES_REVIEW_CACHE_TTL", "0")))
        .isEqualTo(Duration.ZERO);
  }

  /**
   * {@code application.yml}의 기본 문서(프로필 조건이 없는 것)로 {@code trupass.places.review-cache-ttl}을 묶는다. 이
   * 기계의 환경 변수는 보지 않고 {@code env}만 본다.
   */
  private static Duration reviewCacheTtlInYml(Map<String, Object> env) throws IOException {
    MutablePropertySources sources = new MutablePropertySources();
    sources.addLast(new MapPropertySource("env", env));
    for (PropertySource<?> document :
        new YamlPropertySourceLoader()
            .load("application.yml", new ClassPathResource("application.yml"))) {
      if (!document.containsProperty("spring.config.activate.on-profile")) {
        sources.addLast(document);
      }
    }
    return new Binder(
            ConfigurationPropertySources.from(sources),
            new PropertySourcesPlaceholdersResolver(sources))
        .bind("trupass.places.review-cache-ttl", Duration.class)
        .get();
  }

  @Test
  void 여행_정보_client는_키가_없어도_뜨고_부르지_않는다() {
    runner
        .withPropertyValues("trupass.search.mofa.service-key=")
        .run(context -> {
          assertThat(context).hasNotFailed();
          assertThat(context.getBean(TravelInfoClient.class).configured()).isFalse();
        });
  }
}
