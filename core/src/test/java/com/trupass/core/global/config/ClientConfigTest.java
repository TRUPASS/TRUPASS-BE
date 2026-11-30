package com.trupass.core.global.config;

import static org.assertj.core.api.Assertions.assertThat;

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
import com.trupass.core.domain.search.client.StaySearchClient;
import com.trupass.core.domain.search.client.duffel.DuffelFlightSearchClient;
import com.trupass.core.domain.search.client.liteapi.LiteApiStaySearchClient;
import com.trupass.core.domain.trip.client.AgentClient;
import com.trupass.core.domain.trip.client.http.HttpAgentClient;
import org.junit.jupiter.api.Test;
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
          .withUserConfiguration(PropertiesConfig.class, ClientConfig.class)
          .withBean(RestClient.Builder.class, RestClient::builder);

  @Test
  void 기본값은_Mock_구현체다() {
    runner.run(context -> {
      assertThat(context.getBean(MerchantClient.class)).isInstanceOf(MockMerchantClient.class);
      assertThat(context.getBean(PaymentClient.class)).isInstanceOf(MockPgClient.class);
      assertThat(context.getBean(AuditClient.class)).isInstanceOf(LocalFileAuditClient.class);
      // 검색은 아직 구현체가 하나씩이고, 키가 비어 있어도 뜬다(부를 때 SEARCH_NOT_CONFIGURED).
      assertThat(context.getBean(FlightSearchClient.class))
          .isInstanceOf(DuffelFlightSearchClient.class);
      assertThat(context.getBean(StaySearchClient.class))
          .isInstanceOf(LiteApiStaySearchClient.class);
      assertThat(context.getBean(AgentClient.class)).isInstanceOf(HttpAgentClient.class);
      // 장소 추천의 AI 선정은 검색 추천과 같은 agent를 부른다
      assertThat(context.getBean(PlaceSelectionClient.class))
          .isInstanceOf(AgentPlaceSelectionClient.class);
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
}
