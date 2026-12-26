package com.trupass.core.domain.autopayment.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.willAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.trupass.core.domain.document.client.dto.MailClientReqDTO;
import com.trupass.core.domain.document.client.dto.MailClientResDTO;
import com.trupass.core.domain.document.exception.DocumentErrorCode;
import com.trupass.core.domain.search.entity.enums.SearchStatus;
import com.trupass.core.domain.user.service.UserService;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.support.ClockOverride;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/** 조합 안내 메일과 멈추기: 메일을 보낸 때부터 3분을 세고, 보내지 못하면 결제하지 않으며, 어느 길로 멈춰도 결제를 시작하기 전까지만 멈춘다. */
@SpringBootTest(
    properties = {
      "trupass.checkout.resume-enabled=false",
      "trupass.auto-payment.enabled=true",
      "trupass.auto-payment.check-interval=1h",
      "trupass.auto-payment.result-mail-interval=1h",
      "trupass.auto-payment.mail-retry-interval=20ms",
      "trupass.documents.app-url=https://trupass.test",
    })
@AutoConfigureMockMvc
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class AutoPaymentNoticeFlowTest extends AutoPaymentFlowSupport {

  @Container @ServiceConnection
  static final PostgreSQLContainer postgres =
      new PostgreSQLContainer(
          DockerImageName.parse("pgvector/pgvector:0.8.7-pg18")
              .asCompatibleSubstituteFor("postgres"));

  @Container
  @ServiceConnection(name = "redis")
  static final GenericContainer<?> redis =
      new GenericContainer<>(DockerImageName.parse("redis:8.12.0-alpine")).withExposedPorts(6379);

  @Autowired UserService userService;

  // ---------------------------------------------------------------- 메일

  @Test
  void 조합과_확정_금액과_카드와_멈추기_링크를_보내고_그때부터_3분을_센다(CapturedOutput output) throws Exception {
    autoMandate();
    merchant.quotePrice("B", 212_000);
    long searchId = scheduled();

    assertThat(mails).hasSize(1);
    MailClientReqDTO.Mail mail = mails.getFirst();
    assertThat(mail.text())
        .contains("이 메일을 보내고 3분 뒤 자동으로 결제합니다.")
        .contains("KE 703", "KE 704", "신주쿠 호텔", "2026년 12월 18일", "2026년 12월 20일")
        .contains("결제 금액: 512,000원", "검색에서 본 금액은 500,000원", "목업카드 ···· 1234")
        .contains("https://trupass.test/results?searchId=" + searchId + "&versionNo=1")
        .doesNotContain("홍길동", "HONG", "M12345678");
    assertThat(mail.attachments()).isEmpty();
    state(searchId)
        .andExpect(jsonPath("$.result.autoPayment.noticeSentAt").value("2026-12-01T00:00:00Z"))
        .andExpect(jsonPath("$.result.autoPayment.scheduledAt").value("2026-12-01T00:03:00Z"));

    String token = cancelToken(mail);
    assertThat(token).hasSize(43);
    Map<String, Object> row =
        jdbc.queryForMap("SELECT * FROM auto_payments WHERE search_id = ?", searchId);
    assertThat(row.get("cancel_token_hash")).isEqualTo(new CancelToken(token).hash());
    assertThat(row.toString()).as("원문은 저장하지 않는다").doesNotContain(token);
    cancelByToken(token).andExpect(status().isOk());
    assertThat(output.getAll()).as("원문은 로그에 남지 않는다").doesNotContain(token);
  }

  @Test
  void 메일이_한때_나가지_않으면_다시_보내고_보낸_때부터_센다() throws Exception {
    autoMandate();
    AtomicInteger tries = new AtomicInteger();
    willAnswer(
            call -> {
              if (tries.incrementAndGet() < 3) {
                clock.advance(Duration.ofSeconds(30));
                throw new GeneralException(DocumentErrorCode.MAIL_UNAVAILABLE);
              }
              mails.add(call.getArgument(0));
              return new MailClientResDTO.Accepted("m", true);
            })
        .given(mailClient)
        .send(any());
    long searchId = scheduled();

    assertThat(tries).hasValue(3);
    state(searchId)
        .andExpect(jsonPath("$.result.autoPayment.noticeSentAt").value("2026-12-01T00:01:00Z"))
        .andExpect(jsonPath("$.result.autoPayment.scheduledAt").value("2026-12-01T00:04:00Z"));
    cancelByToken(cancelToken(mails.getFirst())).andExpect(status().isOk());
  }

  @Test
  void 검색이_끝나고_2분_안에_보내지_못하면_결제하지_않는다() throws Exception {
    autoMandate();
    willAnswer(
            call -> {
              clock.advance(Duration.ofSeconds(50));
              throw new GeneralException(DocumentErrorCode.MAIL_UNAVAILABLE);
            })
        .given(mailClient)
        .send(any());
    long searchId = startAndFinish(2);
    assertSkipped(searchId, "NOTICE_NOT_SENT");
    state(searchId).andExpect(jsonPath("$.result.autoPayment.scheduledAt").value(nullValue()));
  }

  @Test
  void 메일이_거절되면_다시_보내지_않고_결제하지_않는다() throws Exception {
    autoMandate();
    AtomicInteger tries = new AtomicInteger();
    willAnswer(
            call -> {
              tries.incrementAndGet();
              throw new GeneralException(DocumentErrorCode.MAIL_REJECTED);
            })
        .given(mailClient)
        .send(any());
    assertSkipped(startAndFinish(2), "NOTICE_NOT_SENT");
    assertThat(tries).hasValue(1);
  }

  @Test
  void 보내는_데_오래_걸려_기한을_넘겼거나_견적이_모자라면_보냈어도_결제하지_않는다() throws Exception {
    autoMandate();
    mailTakes(Duration.ofSeconds(121));
    assertSkipped(startAndFinish(2), "NOTICE_NOT_SENT");
    assertThat(mails).hasSize(1);

    clock.set(ClockOverride.T0);
    merchant.quoteExpiresAt(ClockOverride.T0.plusSeconds(215));
    mailTakes(Duration.ofSeconds(40));
    assertSkipped(startAndFinish(2), "QUOTE_TOO_SHORT");
  }

  @Test
  void 메일을_보내는_사이_멈추면_3분을_세지_않는다() throws Exception {
    autoMandate();
    willAnswer(
            call -> {
              cancelByToken(cancelToken(call.getArgument(0))).andExpect(status().isOk());
              mails.add(call.getArgument(0));
              return new MailClientResDTO.Accepted("m", true);
            })
        .given(mailClient)
        .send(any());
    long searchId = startAndFinish(2);
    awaitStatus(searchId, "CANCELLED");
    Thread.sleep(200);
    state(searchId)
        .andExpect(jsonPath("$.result.autoPayment.status").value("CANCELLED"))
        .andExpect(jsonPath("$.result.autoPayment.scheduledAt").value(nullValue()));
  }

  // ---------------------------------------------------------------- 화면에서 멈추기

  @Test
  void 검색하는_중에도_3분을_세는_중에도_멈출_수_있고_두_번_눌러도_된다() throws Exception {
    autoMandate();
    long searching = searchId(start(travelers(2)));
    cancel(autoPaymentId(searching))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.serverTime").value("2026-12-01T00:00:00Z"))
        .andExpect(jsonPath("$.result.autoPayment.status").value("CANCELLED"))
        .andExpect(jsonPath("$.result.autoPayment.reason").value("USER"));
    fixtures.finishSearch(searching, SearchStatus.COMPLETED);
    assertThat(merchant.calls()).as("멈춘 뒤에는 견적도 받지 않는다").isEmpty();

    long searchId = scheduled();
    clock.advance(Duration.ofSeconds(170));
    cancel(autoPaymentId(searchId))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.autoPayment.status").value("CANCELLED"))
        .andExpect(jsonPath("$.result.autoPayment.cancellable").value(false))
        .andExpect(jsonPath("$.result.autoPayment.finishedAt").value("2026-12-01T00:02:50Z"));
    clock.advance(Duration.ofSeconds(5));
    cancel(autoPaymentId(searchId))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.autoPayment.finishedAt").value("2026-12-01T00:02:50Z"));
  }

  @Test
  void 남의_것은_멈출_수_없고_결제를_시작했으면_멈출_수_없다() throws Exception {
    autoMandate();
    long searchId = scheduled();
    long id = autoPaymentId(searchId);
    String token = cancelToken(mails.getFirst());

    var mine = session;
    session = stepUp.verifiedLogin("auto-payment-other-" + UUID.randomUUID());
    cancel(id).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("AUTOPAY404_1"));
    session = mine;
    state(searchId).andExpect(jsonPath("$.result.autoPayment.status").value("SCHEDULED"));

    for (String started : new String[] {"PAYING", "COMPLETED", "FAILED"}) {
      jdbc.update("UPDATE auto_payments SET status = ? WHERE id = ?", started, id);
      cancel(id)
          .andExpect(status().isConflict())
          .andExpect(jsonPath("$.code").value("AUTOPAY409_2"));
      cancelByToken(token)
          .andExpect(status().isConflict())
          .andExpect(jsonPath("$.code").value("AUTOPAY409_2"));
      state(searchId).andExpect(jsonPath("$.result.autoPayment.status").value(started));
    }
  }

  // ---------------------------------------------------------------- 메일 링크로 멈추기

  @Test
  void 로그인하지_않고_메일_링크로_멈추고_GET으로는_멈추지_않는다() throws Exception {
    autoMandate();
    long searchId = scheduled();
    String token = cancelToken(mails.getFirst());

    mockMvc
        .perform(get("/auto-payments/cancel-by-token").param("token", token))
        .andExpect(status().isMethodNotAllowed());
    state(searchId).andExpect(jsonPath("$.result.autoPayment.status").value("SCHEDULED"));

    for (int i = 0; i < 2; i++) {
      cancelByToken(token)
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.result.status").value("CANCELLED"))
          .andExpect(jsonPath("$.result.length()").value(1));
    }
    state(searchId).andExpect(jsonPath("$.result.autoPayment.reason").value("MAIL_LINK"));
  }

  @Test
  void 쓸_수_없는_토큰은_거절하고_값을_로그에_남기지_않는다(CapturedOutput output) throws Exception {
    cancelByToken(CancelToken.issue().value())
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("AUTOPAY404_2"));
    String tooLong = "leak".repeat(30);
    for (String wrong : new String[] {"", " ", tooLong}) {
      cancelByToken(wrong)
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.code").value("COMMON400_1"));
    }
    assertThat(output.getAll()).doesNotContain(tooLong);
  }

  @Test
  void 결제하지_않고_끝난_자동_결제의_링크는_그_상태를_알려_준다() throws Exception {
    autoMandate();
    long searchId = scheduled();
    jdbc.update(
        "UPDATE auto_payments SET status = 'SKIPPED', reason = 'FEATURE_OFF' WHERE search_id = ?",
        searchId);
    cancelByToken(cancelToken(mails.getFirst()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.status").value("SKIPPED"));
  }

  @Test
  void 화면과_메일_링크로_동시에_여러_번_멈춰도_한_번만_멈춘다() throws Exception {
    autoMandate();
    long searchId = scheduled();
    long id = autoPaymentId(searchId);
    String token = cancelToken(mails.getFirst());

    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      List<Future<Integer>> results = new ArrayList<>();
      for (int i = 0; i < 8; i++) {
        boolean byLink = i % 2 == 0;
        results.add(
            pool.submit(() ->
                (byLink ? cancelByToken(token) : cancel(id))
                    .andReturn()
                    .getResponse()
                    .getStatus()));
      }
      for (Future<Integer> result : results) {
        assertThat(result.get()).isEqualTo(200);
      }
    }
    state(searchId).andExpect(jsonPath("$.result.autoPayment.status").value("CANCELLED"));
  }

  // ---------------------------------------------------------------- 저절로 멈추기

  @Test
  void 수정_요청을_보내면_멈춘다() throws Exception {
    autoMandate();
    long searchId = scheduled();
    mockMvc
        .perform(
            post("/searches/" + searchId + "/versions")
                .header("Authorization", session.bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"revisionRequest\":\"더 싼 숙소로\"}"))
        .andExpect(status().isOk());
    assertCancelled(searchId, "REVISION_REQUESTED");
  }

  @Test
  void 다른_검색이라도_직접_주문을_만들면_먼저_멈춘다() throws Exception {
    autoMandate();
    long searchId = scheduled();
    long other = searchId(start(null));
    mockMvc
        .perform(
            post("/checkouts")
                .header("Authorization", session.bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"searchId\":"
                        + other
                        + ",\"versionNo\":1,\"travelerIds\":"
                        + travelers(2)
                        + ",\"personalInfoAgreed\":true}"))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.result.passkeyRequired").value(true));
    assertCancelled(searchId, "DIRECT_PAYMENT");
  }

  @Test
  void 자동_결제가_만든_주문을_직접_승인하려_하면_먼저_멈춘다() throws Exception {
    autoMandate();
    long searchId = scheduled();
    long checkoutId =
        jdbc.queryForObject(
            "SELECT checkout_id FROM auto_payments WHERE search_id = ?", Long.class, searchId);
    // 남의 주문 번호를 보낸 것으로는 멈추지 않는다.
    approve(checkoutId + 1_000_000).andExpect(status().isNotFound());
    state(searchId).andExpect(jsonPath("$.result.autoPayment.status").value("SCHEDULED"));

    approve(checkoutId).andExpect(status().isForbidden()); // 패스키 확인을 받지 않았다.
    assertCancelled(searchId, "DIRECT_PAYMENT");
  }

  @Test
  void 탈퇴하면_멈추고_여행자_번호와_링크를_지운다() throws Exception {
    autoMandate();
    long searchId = scheduled();
    userService.withdraw(userId);

    assertThat(
            jdbc.queryForMap(
                "SELECT status, reason, cardinality(traveler_ids) AS travelers, cancel_token_hash"
                    + " FROM auto_payments WHERE search_id = ?",
                searchId))
        .containsEntry("status", "CANCELLED")
        .containsEntry("reason", "WITHDRAWN")
        .containsEntry("travelers", 0)
        .containsEntry("cancel_token_hash", null);
    cancelByToken(cancelToken(mails.getFirst())).andExpect(status().isNotFound());
  }

  // ---------------------------------------------------------------- 도우미

  private void mailTakes(Duration duration) {
    willAnswer(
            call -> {
              clock.advance(duration);
              mails.add(call.getArgument(0));
              return new MailClientResDTO.Accepted("m", true);
            })
        .given(mailClient)
        .send(any());
  }

  private ResultActions approve(long checkoutId) throws Exception {
    return mockMvc.perform(
        post("/checkouts/" + checkoutId + "/approve").header("Authorization", session.bearer()));
  }

  private void assertCancelled(long searchId, String reason) throws Exception {
    state(searchId)
        .andExpect(jsonPath("$.result.autoPayment.status").value("CANCELLED"))
        .andExpect(jsonPath("$.result.autoPayment.reason").value(reason));
  }
}
