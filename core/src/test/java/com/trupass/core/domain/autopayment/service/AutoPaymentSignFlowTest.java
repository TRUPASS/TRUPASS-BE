package com.trupass.core.domain.autopayment.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.willThrow;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.trupass.core.domain.mandate.service.MandateService;
import com.trupass.core.domain.search.entity.enums.SearchStatus;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/** 검색하면서 켜는 자동 결제의 서명: 서명 하나로 한 번만 켜고, 서명한 조건대로만 결제한다. */
@SpringBootTest(
    properties = {
      "trupass.checkout.resume-interval=200ms",
      "trupass.auto-payment.enabled=true",
      "trupass.auto-payment.check-interval=1h",
      "trupass.auto-payment.result-mail-interval=1h",
      "trupass.auto-payment.mail-retry-interval=20ms",
      "trupass.documents.mail.send-interval=1h",
      "trupass.documents.app-url=https://trupass.test",
    })
@AutoConfigureMockMvc
@Testcontainers
class AutoPaymentSignFlowTest extends AutoPaymentFlowSupport {

  @Container @ServiceConnection
  static final PostgreSQLContainer postgres =
      new PostgreSQLContainer(
          DockerImageName.parse("pgvector/pgvector:0.8.7-pg18")
              .asCompatibleSubstituteFor("postgres"));

  @Container
  @ServiceConnection(name = "redis")
  static final GenericContainer<?> redis =
      new GenericContainer<>(DockerImageName.parse("redis:8.12.0-alpine")).withExposedPorts(6379);

  @Autowired AutoPaymentPayer payer;
  @MockitoSpyBean MandateService mandateService;

  // ---------------------------------------------------------------- 켜기

  @Test
  void 서명한_조건과_원본의_위치를_함께_남긴다() throws Exception {
    autoMandate();
    List<Long> travelers = travelers(2);
    String prepared = body(prepareAuto(travelers, 700_000, ",\"waitMinutes\":5"));
    String payload = JsonPath.read(prepared, "$.result.signedPayload");
    assertThat(payload)
        .contains("\"flightSentence\":\"도쿄 2박\"")
        .contains("\"maxAmount\":700000")
        .contains("\"waitMinutes\":5")
        .contains("\"travelerIds\":[" + travelers.get(0) + "," + travelers.get(1) + "]");
    assertThat(searches()).as("준비는 아무것도 저장하지 않는다").isZero();

    long searchId = searchId(startRaw(signed(prepared)).andExpect(status().isOk()));
    assertThat(jdbc.queryForMap("SELECT * FROM auto_payments WHERE search_id = ?", searchId))
        .containsEntry("max_amount", 700_000L)
        .containsEntry("signed_payload", payload)
        .containsEntry(
            "signing_request_id", JsonPath.<String>read(prepared, "$.result.signingRequestId"))
        .hasEntrySatisfying("audit_location", location -> assertThat(location).isNotNull());
  }

  @Test
  void 서명_없이_보내는_예전_요청은_검색도_시작하지_않는다() throws Exception {
    autoMandate();
    startRaw("{\"travelerIds\":" + travelers(2) + ",\"personalInfoAgreed\":true}")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("COMMON400_1"));
    assertThat(searches()).isZero();
  }

  @Test
  void 남의_패스키나_다른_조건에_한_서명은_받지_않는다() throws Exception {
    autoMandate();
    List<Long> travelers = travelers(2);
    String cheap = body(prepareAuto(travelers, 700_000, ""));
    String expensive = body(prepareAuto(travelers, 900_000, ""));
    startRaw(signed(expensive, device.assertWith(cheap)))
        .andExpect(jsonPath("$.code").value("AUTOPAY400_1"));

    String prepared = body(prepareAuto(travelers, 700_000, ""));
    long other = stepUp.verifiedLogin("auto-payment-other-" + UUID.randomUUID()).userId();
    jdbc.update("UPDATE passkey_credentials SET user_id = ? WHERE user_id = ?", other, userId);
    startRaw(signed(prepared)).andExpect(jsonPath("$.code").value("AUTOPAY400_1"));
    assertThat(searches()).isZero();
  }

  @Test
  void 서명한_문장과_다른_검색은_시작하지_않는다() throws Exception {
    autoMandate();
    String autoPayment = signed(body(prepareAuto(travelers(2), 700_000, "")));
    startRaw(autoPayment, "뉴욕 10박")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("AUTOPAY400_1"));
    assertThat(searches()).isZero();
  }

  @Test
  void 다른_로그인_세션이나_새로_준비한_뒤의_앞_서명은_쓸_수_없다() throws Exception {
    autoMandate();
    List<Long> travelers = travelers(2);
    String first = signed(body(prepareAuto(travelers, 700_000, "")));
    prepareAuto(travelers, 700_000, "").andExpect(status().isOk());
    startRaw(first)
        .andExpect(status().isGone())
        .andExpect(jsonPath("$.code").value("AUTOPAY410_1"));

    String second = signed(body(prepareAuto(travelers, 700_000, "")));
    session = stepUp.verifiedLogin(sub);
    startRaw(second).andExpect(jsonPath("$.code").value("AUTOPAY410_1"));
    assertThat(searches()).isZero();
  }

  @Test
  void 최대_금액은_결제_권한의_한도를_넘을_수_없다() throws Exception {
    autoMandate();
    prepareAuto(travelers(2), 1_000_001, "")
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.code").value("MANDATE422_2"));
    for (String wrong : List.of(",\"waitMinutes\":2", ",\"waitMinutes\":8")) {
      prepareAuto(travelers(2), 700_000, wrong).andExpect(jsonPath("$.code").value("COMMON400_1"));
    }
  }

  @Test
  void 준비한_뒤_결제_권한을_폐기하면_켜지지_않는다() throws Exception {
    long mandateId = autoMandate();
    String autoPayment = signed(body(prepareAuto(travelers(2), 700_000, "")));
    revoke(mandateId);
    startRaw(autoPayment).andExpect(jsonPath("$.code").value("MANDATE404_2"));
    assertThat(searches()).isZero();
  }

  @Test
  void 서명_원본을_보관하지_못하면_검색도_시작하지_않는다() throws Exception {
    autoMandate();
    String autoPayment = signed(body(prepareAuto(travelers(2), 700_000, "")));
    willThrow(new IllegalStateException("audit store down"))
        .given(mandateService)
        .storeMandate(any());
    startRaw(autoPayment)
        .andExpect(status().isInternalServerError())
        .andExpect(jsonPath("$.code").value("MANDATE500_1"));
    assertThat(searches()).isZero();
  }

  @Test
  void 같은_서명을_동시에_여러_번_보내도_검색과_자동_결제는_하나다() throws Exception {
    autoMandate();
    String autoPayment = signed(body(prepareAuto(travelers(2), 700_000, "")));
    int requests = 8;
    CountDownLatch go = new CountDownLatch(1);
    try (ExecutorService pool = Executors.newFixedThreadPool(requests)) {
      Callable<Integer> send =
          () -> {
            go.await();
            return startRaw(autoPayment).andReturn().getResponse().getStatus();
          };
      List<Future<Integer>> sent =
          IntStream.range(0, requests).mapToObj(i -> pool.submit(send)).toList();
      go.countDown();
      int started = 0;
      for (Future<Integer> response : sent) {
        started += response.get() == 200 ? 1 : 0;
      }
      assertThat(started).isEqualTo(1);
    }
    assertThat(searches()).isEqualTo(1);
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM auto_payments WHERE user_id = ?", Integer.class, userId))
        .isEqualTo(1);
  }

  // ---------------------------------------------------------------- 결제

  @Test
  void 확정_금액이_최대_금액을_넘으면_결제하지_않는다() throws Exception {
    autoMandate();
    long searchId = searchId(start(travelers(2), 499_999, "").andExpect(status().isOk()));
    fixtures.finishSearch(searchId, SearchStatus.COMPLETED);
    assertSkipped(searchId, "OVER_MAX_AMOUNT");
    state(searchId)
        .andExpect(jsonPath("$.result.autoPayment.amount").value(500_000))
        .andExpect(jsonPath("$.result.autoPayment.maxAmount").value(499_999));
    assertThat(mails).isEmpty();
  }

  @Test
  void 확정_금액이_최대_금액과_같으면_고른_시간만큼_기다린_뒤_결제한다() throws Exception {
    long searchId = scheduled(",\"waitMinutes\":7");
    assertThat(mails.getLast().subject()).contains("7분 뒤 자동 결제합니다");
    clock.advance(Duration.ofMinutes(7).minusSeconds(1));
    payer.payDue();
    awaitStatus(searchId, "SCHEDULED");
    clock.advance(Duration.ofSeconds(1));
    payer.payDue();
    awaitStatus(searchId, "COMPLETED");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "UPDATE auto_payments SET max_amount = 900000 WHERE search_id = ?",
        "UPDATE auto_payments SET max_amount = NULL WHERE search_id = ?",
        "UPDATE auto_payments SET amount = 500001 WHERE search_id = ?",
        "UPDATE auto_payments SET currency = 'USD' WHERE search_id = ?",
        "UPDATE auto_payments SET traveler_ids = traveler_ids[1:1] WHERE search_id = ?",
        "UPDATE auto_payments SET wait_minutes = 4 WHERE search_id = ?",
        "UPDATE auto_payments SET notice_sent_at = notice_sent_at + interval '1 minute'"
            + " WHERE search_id = ?",
        "UPDATE auto_payments SET signed_payload = NULL WHERE search_id = ?",
        "UPDATE auto_payments SET signing_request_id = 'aps_other' WHERE search_id = ?",
        "UPDATE auto_payments SET max_amount = 900000,"
            + " signed_payload = replace(signed_payload, '500000', '900000') WHERE search_id = ?",
        "UPDATE search_versions SET flight_sentence = '뉴욕 10박' WHERE search_id = ?",
      })
  void 서명한_조건과_하나라도_다르면_결제하지_않고_끝낸다(String tamper) throws Exception {
    long searchId = scheduled("");
    assertThat(jdbc.update(tamper, searchId)).isEqualTo(1);
    clock.advance(Duration.ofMinutes(3));
    payer.payDue();
    state(searchId)
        .andExpect(jsonPath("$.result.autoPayment.status").value("FAILED"))
        .andExpect(jsonPath("$.result.autoPayment.reason").value("TERMS_NOT_SIGNED"))
        .andExpect(jsonPath("$.result.autoPayment.charge").value("NONE"));
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM checkouts WHERE user_id = ? AND approved_at IS NOT NULL",
                Integer.class,
                userId))
        .isZero();
  }

  /** 최대 50만 원으로 켜고, 50만 원 견적을 받아 결제를 기다리는 자동 결제의 검색 번호. */
  private long scheduled(String options) throws Exception {
    autoMandate();
    long searchId = searchId(start(travelers(2), 500_000, options).andExpect(status().isOk()));
    fixtures.finishSearch(searchId, SearchStatus.COMPLETED);
    awaitStatus(searchId, "SCHEDULED");
    return searchId;
  }
}
