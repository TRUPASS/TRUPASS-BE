package com.trupass.core.global.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.anything;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.trupass.core.global.common.IdempotencyKey;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.slf4j.event.KeyValuePair;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

class CheckoutContextInterceptorTest {

  private static final String KEY = "ab+c/d==";

  private final Logger logger = (Logger) LoggerFactory.getLogger(CheckoutContextInterceptor.class);
  private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
  private Level previousLevel;

  @BeforeEach
  void attachAppender() {
    previousLevel = logger.getLevel();
    logger.setLevel(Level.INFO);
    appender.start();
    logger.addAppender(appender);
  }

  @AfterEach
  void detachAppender() {
    logger.detachAppender(appender);
    appender.stop();
    logger.setLevel(previousLevel);
  }

  @Test
  void MDC의_checkout_id와_멱등키가_헤더로_나간다() {
    RestClient.Builder builder =
        RestClient.builder().requestInterceptor(new CheckoutContextInterceptor());
    MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    RestClient client = builder.baseUrl("http://merchant.test").build();
    IdempotencyKey key = IdempotencyKey.of("co_1", "A", "HOLD");

    server
        .expect(requestTo("http://merchant.test/merchants/A/holds"))
        .andExpect(method(HttpMethod.POST))
        .andExpect(header(CheckoutMdc.HEADER, "co_1"))
        .andExpect(header(IdempotencyKey.HEADER, "co_1:A:HOLD"))
        .andRespond(withSuccess());

    try (MDC.MDCCloseable ignored = MDC.putCloseable(CheckoutMdc.KEY, "co_1")) {
      client
          .post()
          .uri("/merchants/{id}/holds", "A")
          .headers(key.asHeader())
          .retrieve()
          .toBodilessEntity();
    }
    server.verify();
  }

  @Test
  void 성공_로그의_주소에는_쿼리를_남기지_않는다() {
    RestClient.Builder builder =
        RestClient.builder().requestInterceptor(new CheckoutContextInterceptor());
    MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    RestClient client = builder.build();
    server.expect(anything()).andRespond(withSuccess());

    client
        .get()
        .uri("https://api.test/a?ServiceKey={k}&returnType=JSON", KEY)
        .retrieve()
        .toBodilessEntity();

    server.verify();
    ILoggingEvent event = onlyEvent(Level.INFO);
    assertThat(url(event)).isEqualTo("https://api.test/a");
    assertThat(allLoggedText()).doesNotContain("ab%2Bc", "ab+c");
  }

  @Test
  void 실패_로그의_주소에도_쿼리를_남기지_않는다() {
    RestClient.Builder builder =
        RestClient.builder().requestInterceptor(new CheckoutContextInterceptor());
    MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    RestClient client = builder.build();
    server.expect(anything()).andRespond(withException(new SocketTimeoutException()));

    assertThatThrownBy(() ->
            client
                .get()
                .uri("https://api.test/a?ServiceKey={k}&returnType=JSON", KEY)
                .retrieve()
                .toBodilessEntity())
        .isInstanceOf(ResourceAccessException.class);

    ILoggingEvent event = onlyEvent(Level.WARN);
    assertThat(url(event)).doesNotContain("?").isEqualTo("https://api.test/a");
    assertThat(allLoggedText()).doesNotContain("ab%2Bc", "ab+c");
  }

  @Test
  void 쿼리가_없는_주소는_그대로_남긴다() {
    RestClient.Builder builder =
        RestClient.builder().requestInterceptor(new CheckoutContextInterceptor());
    MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    RestClient client = builder.build();
    server.expect(anything()).andRespond(withSuccess());

    client.get().uri("https://api.test/a/b").retrieve().toBodilessEntity();

    server.verify();
    assertThat(url(onlyEvent(Level.INFO))).isEqualTo("https://api.test/a/b");
  }

  @ParameterizedTest
  @CsvSource({
    "api_key, abc+def",
    "api_key, ab%2Bc",
    "serviceKey, abc+def",
    "serviceKey, ab%2Bc",
    "ServiceKey, abc+def",
    "ServiceKey, ab%2Bc"
  })
  void 쿼리_키_이름과_값에_상관없이_잘라_낸다(String name, String value) {
    String cut =
        CheckoutContextInterceptor.loggable(
            URI.create("https://api.test/v1/search.json?" + name + "=" + value + "&gl=kr#top"));

    assertThat(cut).doesNotContain(value).isEqualTo("https://api.test/v1/search.json");
  }

  @ParameterizedTest
  @CsvSource({
    "https://api.test/v1/billing/bk_live_Zx9, https://api.test/v1/billing/-",
    "https://api.test/v1/billing/bk%2Blive%3D%3D?a=1, https://api.test/v1/billing/-",
    "https://api.test/v1/billing/authorizations/issue,"
        + " https://api.test/v1/billing/authorizations/issue",
    "https://api.test/v1/payments/pay_1/cancel, https://api.test/v1/payments/pay_1/cancel"
  })
  void 경로에_실린_빌링키는_가리고_다른_주소는_그대로_남긴다(String url, String logged) {
    assertThat(CheckoutContextInterceptor.loggable(URI.create(url))).isEqualTo(logged);
  }

  private ILoggingEvent onlyEvent(Level level) {
    List<ILoggingEvent> events =
        appender.list.stream().filter(event -> event.getLevel() == level).toList();
    assertThat(events).hasSize(1);
    return events.getFirst();
  }

  private static String url(ILoggingEvent event) {
    return event.getKeyValuePairs().stream()
        .filter(pair -> "url".equals(pair.key))
        .map(pair -> String.valueOf(pair.value))
        .findFirst()
        .orElseThrow();
  }

  /** 모든 이벤트의 메시지·키-값·완성된 메시지를 이어 붙인 글. */
  private String allLoggedText() {
    List<String> texts = new ArrayList<>();
    for (ILoggingEvent event : appender.list) {
      texts.add(event.getMessage());
      texts.add(event.getFormattedMessage());
      List<KeyValuePair> pairs = event.getKeyValuePairs();
      if (pairs != null) {
        pairs.forEach(pair -> texts.add(pair.key + "=" + Objects.toString(pair.value)));
      }
    }
    return String.join("\n", texts);
  }
}
