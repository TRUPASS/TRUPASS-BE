package com.trupass.core.domain.autopayment.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willAnswer;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.trupass.core.domain.mandate.service.MandateService;
import com.trupass.core.domain.user.event.UserWithdrawnEvent;
import com.trupass.core.support.AutoPaymentFixtures;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/** 조건부 자동 결제 걸기 · 보기 · 멈추기. */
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
class PriceWatchRegisterFlowTest extends PriceWatchFlowSupport {

  @Container @ServiceConnection
  static final PostgreSQLContainer postgres =
      new PostgreSQLContainer(
          DockerImageName.parse("pgvector/pgvector:0.8.7-pg18")
              .asCompatibleSubstituteFor("postgres"));

  @Container
  @ServiceConnection(name = "redis")
  static final GenericContainer<?> redis =
      new GenericContainer<>(DockerImageName.parse("redis:8.12.0-alpine")).withExposedPorts(6379);

  @Autowired ApplicationEventPublisher events;
  @Autowired TransactionTemplate transaction;

  @MockitoSpyBean MandateService mandateService;

  @Test
  void 걸면_조건과_목표가를_저장하고_오후_9시에_처음_확인한다() throws Exception {
    long watchId = registered();

    watches()
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.priceWatches.length()").value(1))
        .andExpect(jsonPath("$.result.priceWatches[0].priceWatchId").value(watchId))
        .andExpect(jsonPath("$.result.priceWatches[0].status").value("WATCHING"))
        .andExpect(jsonPath("$.result.priceWatches[0].destination").value("도쿄"))
        .andExpect(jsonPath("$.result.priceWatches[0].departureDate").value("2026-12-18"))
        .andExpect(jsonPath("$.result.priceWatches[0].targetAmount").value(500_000))
        .andExpect(jsonPath("$.result.priceWatches[0].deadline").value("2026-12-10"))
        .andExpect(jsonPath("$.result.priceWatches[0].nextCheckAt").value("2026-12-01T12:00:00Z"))
        .andExpect(jsonPath("$.result.priceWatches[0].active").value(true));
    assertThat(merchant.calls()).isEmpty();
  }

  @Test
  void 서명한_조건_전체와_서명_원본을_남긴다() throws Exception {
    long watchId = registered(",\"waitMinutes\":5,\"checkHour\":10");
    Map<String, Object> row = watch(watchId);
    String payload = (String) row.get("signed_payload");
    assertThat(JsonPath.<Integer>read(payload, "$.targetAmount")).isEqualTo(500_000);
    assertThat(JsonPath.<String>read(payload, "$.deadline")).isEqualTo("2026-12-10");
    assertThat(JsonPath.<List<String>>read(payload, "$.checkTimes"))
        .containsExactly("10:00", "22:00");
    assertThat(JsonPath.<Integer>read(payload, "$.waitMinutes")).isEqualTo(5);
    assertThat(JsonPath.<Boolean>read(payload, "$.nightPaymentAgreed")).isFalse();
    assertThat(JsonPath.<List<Integer>>read(payload, "$.travelerIds")).hasSize(2);

    // 보관소의 그 위치에 같은 원문이 있고 해시가 DB와 맞는다.
    String location = (String) row.get("audit_location");
    int offset = Integer.parseInt(location.substring(location.lastIndexOf('#') + 1));
    String line =
        Files.readString(Path.of(location.substring(0, location.lastIndexOf('#'))))
            .substring(offset)
            .lines()
            .findFirst()
            .orElseThrow();
    byte[] stored = Base64.getDecoder().decode(JsonPath.<String>read(line, "$.payload"));
    assertThat(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(stored)))
        .isEqualTo(row.get("audit_sha256"));
    assertThat(JsonPath.<String>read(new String(stored, StandardCharsets.UTF_8), "$.signedPayload"))
        .isEqualTo(payload);
  }

  @Test
  void 패스키가_없으면_서명을_준비할_수_없다() throws Exception {
    autoMandate();
    jdbc.update("DELETE FROM passkey_credentials WHERE user_id = ?", userId);
    long searchId = watchFixtures.source(userId, 380_000, 220_000);
    prepare(searchId, TARGET, "2026-12-10", travelers(2), "")
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("PASSKEY403_1"));
  }

  @Test
  void 다른_조건에_한_서명으로는_걸_수_없고_그_서명_요청은_버린다() throws Exception {
    autoMandate();
    long searchId = watchFixtures.source(userId, 380_000, 220_000);
    List<Long> travelers = travelers(2);
    String cheap = body(prepare(searchId, 400_000, "2026-12-10", travelers, ""));
    String signedCheap = device.assertWith(cheap);
    String expensive = body(prepare(searchId, TARGET, "2026-12-10", travelers, ""));

    submit(expensive, signedCheap).andExpect(jsonPath("$.code").value("AUTOPAY400_1"));
    submit(expensive, device.assertWith(expensive))
        .andExpect(status().isGone())
        .andExpect(jsonPath("$.code").value("AUTOPAY410_1"));
    submit(cheap, signedCheap).andExpect(jsonPath("$.code").value("AUTOPAY410_1"));
    assertThat(count()).isZero();
  }

  @Test
  void 형식이_틀린_서명은_서명_요청을_쓰지_않는다() throws Exception {
    autoMandate();
    long searchId = watchFixtures.source(userId, 380_000, 220_000);
    String prepared = body(prepare(searchId, TARGET, "2026-12-10", travelers(2), ""));
    submit(prepared, "{\"id\":\"x\"}").andExpect(jsonPath("$.code").value("AUTOPAY400_1"));
    submit(prepared, device.assertWith(prepared)).andExpect(status().isOk());
  }

  @Test
  void 다른_로그인_세션에서는_걸_수_없다() throws Exception {
    autoMandate();
    long searchId = watchFixtures.source(userId, 380_000, 220_000);
    String prepared = body(prepare(searchId, TARGET, "2026-12-10", travelers(2), ""));
    String sub =
        jdbc.queryForObject("SELECT google_sub FROM users WHERE id = ?", String.class, userId);
    session = stepUp.verifiedLogin(sub);
    assertThat(session.userId()).isEqualTo(userId);
    submit(prepared, device.assertWith(prepared))
        .andExpect(jsonPath("$.code").value("AUTOPAY410_1"));
    assertThat(count()).isZero();
  }

  @Test
  void 서명한_뒤_걸_수_없게_됐으면_저장하지_않는다() throws Exception {
    long mandateId = autoMandate();
    long searchId = watchFixtures.source(userId, 380_000, 220_000);
    String prepared = body(prepare(searchId, TARGET, "2026-12-10", travelers(2), ""));
    revoke(mandateId);
    submit(prepared, device.assertWith(prepared))
        .andExpect(jsonPath("$.code").value("MANDATE404_2"));
    assertThat(count()).isZero();
  }

  @Test
  void 서명을_보관하는_사이_날짜가_바뀌어_기한이_오늘이_되면_걸지_않는다() throws Exception {
    autoMandate();
    long searchId = watchFixtures.source(userId, 380_000, 220_000);
    String prepared = body(prepare(searchId, TARGET, "2026-12-02", travelers(2), ""));
    willAnswer(
            call -> {
              clock.set(Instant.parse("2026-12-01T15:00:00Z"));
              return call.callRealMethod();
            })
        .given(mandateService)
        .storeMandate(any());
    submit(prepared, device.assertWith(prepared))
        .andExpect(jsonPath("$.code").value("AUTOPAY422_2"));
    assertThat(count()).isZero();
  }

  @Test
  void 같은_서명을_동시에_여러_번_보내도_하나만_걸린다() throws Exception {
    autoMandate();
    long searchId = watchFixtures.source(userId, 380_000, 220_000);
    String prepared = body(prepare(searchId, TARGET, "2026-12-10", travelers(2), ""));
    String credential = device.assertWith(prepared);
    AtomicInteger created = new AtomicInteger();
    AtomicInteger refused = new AtomicInteger();
    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      for (int i = 0; i < 8; i++) {
        pool.submit(() -> {
          int result = submit(prepared, credential).andReturn().getResponse().getStatus();
          (result == 200 ? created : result == 410 ? refused : new AtomicInteger())
              .incrementAndGet();
          return null;
        });
      }
    }
    assertThat(created).hasValue(1);
    assertThat(refused).hasValue(7);
    assertThat(count()).isEqualTo(1);
  }

  @Test
  void 이미_걸었으면_서명을_준비할_수_없다() throws Exception {
    registered();
    long searchId = watchFixtures.source(userId, 380_000, 220_000);
    prepare(searchId, TARGET, "2026-12-10", travelers(2), "")
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("AUTOPAY409_3"));
  }

  @Test
  void 검색은_회원_행을_잠그기_전에_읽어_DB_연결을_두_개_잡지_않는다() throws Exception {
    AtomicBoolean insideTransaction = new AtomicBoolean();
    given(searchQueryService.selectedTrip(eq(userId), anyLong(), anyInt()))
        .willAnswer(call -> {
          insideTransaction.set(TransactionSynchronizationManager.isActualTransactionActive());
          return AutoPaymentFixtures.tokyo(call.getArgument(1), 2);
        });
    registered();
    assertThat(insideTransaction).isFalse();
  }

  @Test
  void 기한은_내일부터_30일_안이고_출발일보다_앞이어야_한다() throws Exception {
    autoMandate();
    long searchId = watchFixtures.source(userId, 380_000, 220_000);
    List<Long> travelers = travelers(2);
    refuse(searchId, TARGET, "2026-12-01", travelers, "AUTOPAY422_2");
    refuse(searchId, TARGET, "2026-12-18", travelers, "AUTOPAY422_2");
    jdbc.update(
        "UPDATE search_versions SET departure_date = '2027-03-01' WHERE search_id = ?", searchId);
    refuse(searchId, TARGET, "2027-01-01", travelers, "AUTOPAY422_2");
    register(searchId, TARGET, "2026-12-31", travelers).andExpect(status().isOk());
  }

  @Test
  void 결제_권한이_기한_전에_끝나거나_한도가_모자라면_걸_수_없다() throws Exception {
    long mandateId = autoMandate();
    long searchId = watchFixtures.source(userId, 380_000, 220_000);
    List<Long> travelers = travelers(2);
    jdbc.update("UPDATE mandates SET valid_until = '2026-12-09' WHERE id = ?", mandateId);
    refuse(searchId, TARGET, "2026-12-10", travelers, "AUTOPAY422_3");
    register(searchId, TARGET, "2026-12-09", travelers).andExpect(status().isOk());

    setUp();
    fixtures.mandate(userId, cardId, 499_999, 2_000_000, "AUTO_AFTER_NOTICE");
    long limited = watchFixtures.source(userId, 380_000, 220_000);
    refuse(limited, TARGET, "2026-12-10", travelers(2), "MANDATE422_2");
  }

  @Test
  void 지금_가격이_목표가_이하이거나_여행자가_맞지_않으면_걸_수_없다() throws Exception {
    autoMandate();
    long searchId = watchFixtures.source(userId, 380_000, 220_000);
    refuse(searchId, 600_000, "2026-12-10", travelers(2), "AUTOPAY422_1");
    refuse(searchId, TARGET, "2026-12-10", travelers(1), "CHECKOUT400_2");
    refuse(
        searchId,
        TARGET,
        "2026-12-10",
        List.of(
            fixtures.traveler(userId, VALID_PASSPORT),
            fixtures.traveler(userId, LocalDate.of(2026, 12, 19))),
        "CHECKOUT400_4");
  }

  @Test
  void 자동_결제를_허락하지_않은_권한이거나_남의_검색이면_걸_수_없다() throws Exception {
    long searchId = watchFixtures.source(userId, 380_000, 220_000);
    List<Long> travelers = travelers(2);
    refuse(searchId, TARGET, "2026-12-10", travelers, "MANDATE404_2");
    fixtures.mandate(userId, cardId, 1_000_000, 2_000_000, "AUTO_WITHIN_LIMIT");
    refuse(searchId, TARGET, "2026-12-10", travelers, "MANDATE409_2");

    setUp();
    autoMandate();
    refuse(searchId, TARGET, "2026-12-10", travelers(2), "SEARCH404_1");
  }

  @Test
  void 멈추면_다시_걸_수_있고_남의_것은_멈출_수_없다() throws Exception {
    long watchId = registered();
    cancelWatch(watchId)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.status").value("CANCELLED"))
        .andExpect(jsonPath("$.result.reason").value("USER"))
        .andExpect(jsonPath("$.result.active").value(false));
    cancelWatch(watchId).andExpect(status().isOk());

    long searchId = watchFixtures.source(userId, 380_000, 220_000);
    register(searchId, TARGET, "2026-12-10", travelers(2)).andExpect(status().isOk());

    setUp();
    cancelWatch(watchId).andExpect(jsonPath("$.code").value("AUTOPAY404_3"));
  }

  @Test
  void 탈퇴하면_멈추고_여행자_번호를_지운다() throws Exception {
    long watchId = registered();
    transaction.executeWithoutResult(tx -> events.publishEvent(new UserWithdrawnEvent(userId)));
    assertThat(watch(watchId))
        .containsEntry("status", "CANCELLED")
        .containsEntry("reason", "WITHDRAWN");
    assertThat(
            jdbc.queryForObject(
                "SELECT cardinality(traveler_ids) FROM price_watches WHERE id = ?",
                Integer.class,
                watchId))
        .isZero();
  }

  private void refuse(
      long searchId, long target, String deadline, List<Long> travelers, String code)
      throws Exception {
    register(searchId, target, deadline, travelers).andExpect(jsonPath("$.code").value(code));
    assertThat(count()).isZero();
  }

  private int count() {
    return jdbc.queryForObject(
        "SELECT count(*) FROM price_watches WHERE user_id = ?", Integer.class, userId);
  }
}
