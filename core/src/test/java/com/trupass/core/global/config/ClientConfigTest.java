package com.trupass.core.global.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.trupass.core.domain.mandate.client.AuditClient;
import com.trupass.core.domain.mandate.client.localfile.LocalFileAuditClient;
import com.trupass.core.domain.mandate.client.s3.S3AuditClient;
import com.trupass.core.domain.merchant.client.MerchantClient;
import com.trupass.core.domain.merchant.client.duffel.DuffelMerchantClient;
import com.trupass.core.domain.merchant.client.mock.MockMerchantClient;
import com.trupass.core.domain.payment.client.PaymentClient;
import com.trupass.core.domain.payment.client.mock.MockPgClient;
import com.trupass.core.domain.payment.client.toss.TossPaymentClient;
import com.trupass.core.domain.place.client.PlaceSelectionClient;
import com.trupass.core.domain.place.client.agent.AgentPlaceSelectionClient;
import com.trupass.core.domain.place.client.mock.MockPlaceSelectionClient;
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
import com.trupass.core.domain.trip.client.AgentClient;
import com.trupass.core.domain.trip.client.http.HttpAgentClient;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.time.Duration;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

class ClientConfigTest {

  @Configuration(proxyBeanMethods = false)
  @EnableConfigurationProperties(TrupassProperties.class)
  static class PropertiesConfig {}

  private final ApplicationContextRunner runner =
      new ApplicationContextRunner()
          .withUserConfiguration(PropertiesConfig.class, ClockConfig.class, ClientConfig.class)
          .withBean(RestClient.Builder.class, RestClient::builder);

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
  void 설정_한_줄로_실제_구현체로_바뀐다() {
    runner
        .withPropertyValues(
            "trupass.clients.merchant=duffel",
            "trupass.clients.payment=toss",
            "trupass.clients.audit=s3")
        .run(context -> {
          assertThat(context.getBean(MerchantClient.class))
              .isInstanceOf(DuffelMerchantClient.class);
          assertThat(context.getBean(PaymentClient.class)).isInstanceOf(TossPaymentClient.class);
          assertThat(context.getBean(AuditClient.class)).isInstanceOf(S3AuditClient.class);
        });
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
  void 여행_정보_client는_키가_없어도_뜨고_부르지_않는다() {
    runner
        .withPropertyValues("trupass.search.mofa.service-key=")
        .run(context -> {
          assertThat(context).hasNotFailed();
          assertThat(context.getBean(TravelInfoClient.class).configured()).isFalse();
        });
  }
}
