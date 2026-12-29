package com.trupass.core.domain.autopayment.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/** 사용자가 고른 재검색 일정 · 대기 시간 · 밤 결제 동의를 지킨다. */
@SpringBootTest(
    properties = {
      "trupass.checkout.resume-interval=200ms",
      "trupass.auto-payment.enabled=true",
      "trupass.auto-payment.check-interval=1h",
      "trupass.auto-payment.price-watch.check-interval=1h",
      "trupass.auto-payment.result-mail-interval=1h",
      "trupass.auto-payment.mail-retry-interval=20ms",
      "trupass.documents.mail.send-interval=1h",
      "trupass.documents.app-url=https://trupass.test",
    })
@AutoConfigureMockMvc
@Testcontainers
class PriceWatchTermsFlowTest extends PriceWatchFlowSupport {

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

  // ---------------------------------------------------------------- 고르기

  @Test
  void 고르지_않으면_12시간마다_오전_오후_9시대에_검색하고_3분을_기다린다() throws Exception {
    registered();
    watches()
        .andExpect(jsonPath("$.result.priceWatches[0].intervalHours").value(12))
        .andExpect(jsonPath("$.result.priceWatches[0].checkTimes[0]").value("09:00"))
        .andExpect(jsonPath("$.result.priceWatches[0].checkTimes[1]").value("21:00"))
        .andExpect(jsonPath("$.result.priceWatches[0].waitMinutes").value(3))
        .andExpect(jsonPath("$.result.priceWatches[0].nightPaymentAgreed").value(false));
  }

  @Test
  void 하루_한_번_고른_시간대에만_검색한다() throws Exception {
    long watchId = registered(",\"intervalHours\":24,\"checkHour\":14");
    watches()
        .andExpect(jsonPath("$.result.priceWatches[0].checkTimes.length()").value(1))
        .andExpect(jsonPath("$.result.priceWatches[0].nextCheckAt").value("2026-12-01T05:00:00Z"));
    at("2026-12-01T14:00:00");
    runner.runDue();
    watchFixtures.finish(roundSearch(watchId), 380_000, 220_000);
    assertThat(nextCheckAt(watchId)).isEqualTo(seoul("2026-12-02T14:00:00"));
  }

  @Test
  void 없는_간격이나_시간대나_대기_시간은_받지_않는다() throws Exception {
    autoMandate();
    long searchId = watchFixtures.source(userId, 380_000, 220_000);
    List<Long> travelers = travelers(2);
    for (String wrong :
        List.of(
            ",\"intervalHours\":6",
            ",\"checkHour\":24",
            ",\"waitMinutes\":2",
            ",\"waitMinutes\":8")) {
      register(searchId, TARGET, "2026-12-10", travelers, wrong)
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.code").value("COMMON400_1"));
    }
  }

  @Test
  void 검색하는_시각이_밤에_걸리면_동의해야_걸_수_있다() throws Exception {
    autoMandate();
    long searchId = watchFixtures.source(userId, 380_000, 220_000);
    List<Long> travelers = travelers(2);
    // 12시간 간격의 11시대는 23시대에도, 19시대는 7시대에도 검색한다.
    for (String night :
        List.of(
            ",\"checkHour\":11",
            ",\"checkHour\":19",
            ",\"intervalHours\":24,\"checkHour\":23",
            ",\"intervalHours\":24,\"checkHour\":7")) {
      register(searchId, TARGET, "2026-12-10", travelers, night)
          .andExpect(jsonPath("$.code").value("AUTOPAY422_4"));
    }
    register(
            searchId,
            TARGET,
            "2026-12-10",
            travelers,
            ",\"checkHour\":11,\"nightPaymentAgreed\":true")
        .andExpect(status().isOk());
  }

  // ---------------------------------------------------------------- 대기 시간

  @Test
  void 고른_대기_시간을_메일에_적고_그만큼_기다린_뒤_결제한다() throws Exception {
    long watchId = registered(",\"waitMinutes\":7");
    startRound(watchId);
    reachTarget(watchId);
    awaitStatus(roundSearch(watchId), "SCHEDULED");
    assertThat(mails.getLast().subject()).contains("7분 뒤 자동 결제합니다");

    clock.advance(Duration.ofMinutes(7).minusSeconds(1));
    payer.payDue();
    assertThat(watchStatus(watchId)).isEqualTo("BUYING");
    clock.advance(Duration.ofSeconds(1));
    payer.payDue();
    awaitWatch(watchId, "COMPLETED");
  }

  // ---------------------------------------------------------------- 밤

  @Test
  void 밤으로_밀린_회차는_검색하지_않고_아침_회차를_기다린다() throws Exception {
    long watchId = registered();
    int before = searches();
    at("2026-12-01T23:00:00");
    runner.runDue();
    assertThat(watchStatus(watchId)).isEqualTo("WATCHING");
    assertThat(searches()).isEqualTo(before);
    assertThat(nextCheckAt(watchId)).isEqualTo(seoul("2026-12-02T09:00:00"));
  }

  @Test
  void 결제할_때_밤이_되면_견적도_받지_않고_다음_회차를_기다린다() throws Exception {
    long watchId = registered();
    at("2026-12-01T22:57:00");
    runner.runDue();
    reachTarget(watchId);
    assertThat(watchStatus(watchId)).isEqualTo("WATCHING");
    assertThat(autoPayments()).isZero();
    assertThat(merchant.calls()).isEmpty();
  }

  @Test
  void 기다리는_사이_서버가_꺼졌다가_밤에_켜져도_결제하지_않는다() throws Exception {
    long watchId = registered();
    at("2026-12-01T22:55:00");
    runner.runDue();
    reachTarget(watchId);
    awaitStatus(roundSearch(watchId), "SCHEDULED");

    at("2026-12-01T23:01:00");
    payer.payDue();
    assertThat(watchStatus(watchId)).isEqualTo("WATCHING");
    assertThat(nextCheckAt(watchId)).isEqualTo(seoul("2026-12-02T09:00:00"));
    assertThat(
            jdbc.queryForObject(
                "SELECT reason FROM auto_payments WHERE price_watch_id = ?", String.class, watchId))
        .isEqualTo("NIGHT_NOT_AGREED");
    assertNotApproved();
  }

  @Test
  void 밤_결제에_동의했으면_밤에도_결제한다() throws Exception {
    long watchId = registered(",\"intervalHours\":24,\"checkHour\":2,\"nightPaymentAgreed\":true");
    at("2026-12-02T02:00:00");
    runner.runDue();
    reachTarget(watchId);
    awaitStatus(roundSearch(watchId), "SCHEDULED");
    clock.advance(Duration.ofMinutes(3));
    payer.payDue();
    awaitWatch(watchId, "COMPLETED");
  }

  // ---------------------------------------------------------------- 서명한 조건

  @ParameterizedTest
  @ValueSource(
      strings = {
        "UPDATE price_watches SET target_amount = 900000 WHERE id = ?",
        "UPDATE price_watches SET deadline_at = deadline_at + interval '1 day' WHERE id = ?",
        "UPDATE price_watches SET wait_minutes = 4 WHERE id = ?",
        "UPDATE price_watches SET night_payment_agreed = true WHERE id = ?",
        "UPDATE price_watches SET check_hour = 10 WHERE id = ?",
        "UPDATE price_watches SET traveler_ids = traveler_ids[1:1] WHERE id = ?",
        "UPDATE price_watches SET signed_payload = NULL WHERE id = ?",
        "UPDATE price_watches SET target_amount = 900000,"
            + " signed_payload = replace(signed_payload, '500000', '900000') WHERE id = ?",
        "UPDATE auto_payments SET amount = 500001 WHERE price_watch_id = ?",
        "UPDATE auto_payments SET traveler_ids = '{}' WHERE price_watch_id = ?",
        "UPDATE auto_payments SET notice_sent_at = notice_sent_at + interval '1 minute'"
            + " WHERE price_watch_id = ?",
      })
  void 서명한_조건과_하나라도_다르면_결제하지_않고_끝낸다(String tamper) throws Exception {
    long watchId = registered();
    startRound(watchId);
    reachTarget(watchId);
    awaitStatus(roundSearch(watchId), "SCHEDULED");
    jdbc.update(tamper, watchId);

    clock.advance(Duration.ofMinutes(3));
    payer.payDue();
    assertThat(watch(watchId))
        .containsEntry("status", "FAILED")
        .containsEntry("reason", "TERMS_NOT_SIGNED");
    assertNotApproved();
  }

  // ---------------------------------------------------------------- 도우미

  private void assertNotApproved() {
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM checkouts WHERE user_id = ? AND approved_at IS NOT NULL",
                Integer.class,
                userId))
        .isZero();
  }

  private void at(String seoulTime) {
    clock.set(seoul(seoulTime));
    merchant.quoteExpiresAt(clock.instant().plus(Duration.ofMinutes(15)));
  }

  private void reachTarget(long watchId) {
    watchFixtures.finish(roundSearch(watchId), 300_000, 200_000);
  }

  private Instant nextCheckAt(long watchId) {
    return ((java.sql.Timestamp) watch(watchId).get("next_check_at")).toInstant();
  }

  private static Instant seoul(String time) {
    return OffsetDateTime.parse(time + "+09:00").toInstant();
  }
}
