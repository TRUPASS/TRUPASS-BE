package com.trupass.core.domain.document.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.trupass.core.domain.auth.client.GoogleAuthClient;
import com.trupass.core.domain.checkout.event.CheckoutCancelledEvent;
import com.trupass.core.domain.checkout.event.CheckoutCompletedEvent;
import com.trupass.core.domain.document.client.MailClient;
import com.trupass.core.domain.document.client.dto.MailClientReqDTO;
import com.trupass.core.domain.document.client.dto.MailClientResDTO;
import com.trupass.core.domain.document.exception.DocumentErrorCode;
import com.trupass.core.domain.trip.event.DepartureReminderEvent;
import com.trupass.core.domain.trip.event.DepartureReminderEvent.Timing;
import com.trupass.core.domain.user.service.UserService;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.support.BookedTripTestSupport;
import com.trupass.core.support.ClockOverride;
import com.trupass.core.support.MutableClock;
import com.trupass.core.support.StepUpTestSupport;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/** 여행 문서함 · PDF · 확정 메일 발송. 주문은 행을 직접 넣고, 메일 연동은 가짜다. 발송 주기는 돌지 않게 하고 직접 부른다. */
@SpringBootTest(
    properties = {
      "trupass.checkout.resume-enabled=false",
      "trupass.documents.mail.send-interval=1h"
    })
@AutoConfigureMockMvc
@Testcontainers
@Import({StepUpTestSupport.class, ClockOverride.class, BookedTripTestSupport.class})
class DocumentFlowTest {

  @Container @ServiceConnection
  static final PostgreSQLContainer postgres =
      new PostgreSQLContainer(
          DockerImageName.parse("pgvector/pgvector:0.8.7-pg18")
              .asCompatibleSubstituteFor("postgres"));

  @Container
  @ServiceConnection(name = "redis")
  static final GenericContainer<?> redis =
      new GenericContainer<>(DockerImageName.parse("redis:8.12.0-alpine")).withExposedPorts(6379);

  @Autowired MockMvc mockMvc;
  @Autowired JdbcTemplate jdbc;
  @Autowired StepUpTestSupport stepUp;
  @Autowired MutableClock clock;
  @Autowired BookedTripTestSupport bookings;
  @Autowired ApplicationEventPublisher events;
  @Autowired TransactionTemplate transaction;
  @Autowired DocumentMailSender sender;
  @Autowired DocumentMailStore store;
  @Autowired UserService userService;

  @MockitoBean GoogleAuthClient googleAuthClient;
  @MockitoBean MailClient mailClient;

  private String sub;
  private StepUpTestSupport.Session session;
  private long tripId;

  @BeforeEach
  void setUp() throws Exception {
    jdbc.update("DELETE FROM document_mails");
    clock.set(ClockOverride.T0);
    sub = "document-" + UUID.randomUUID();
    session = stepUp.verifiedLogin(sub);
    tripId = bookings.trip(session.userId(), "COMPLETED", null, "2026-12-18", 3);
    bookings.traveler(tripId, 1, "홍길동", "HONG", "GILDONG");
    given(mailClient.send(any())).willReturn(new MailClientResDTO.Accepted("m-1", true));
  }

  // ---------------------------------------------------------------- 문서

  @Test
  void 문서함은_세_문서를_주고_보낸_적이_없으면_메일은_null이다() throws Exception {
    list()
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.documents.length()").value(3))
        .andExpect(jsonPath("$.result.documents[0].type").value("RECEIPT"))
        .andExpect(jsonPath("$.result.documents[0].title").value("결제 영수증"))
        .andExpect(jsonPath("$.result.documents[0].fileName").value(fileName("-receipt")))
        .andExpect(jsonPath("$.result.documents[1].type").value("FLIGHT"))
        .andExpect(jsonPath("$.result.documents[2].type").value("STAY"))
        .andExpect(jsonPath("$.result.mail").isEmpty());
  }

  @Test
  void PDF는_하나씩_또는_모두_한_파일로_내려받는다() throws Exception {
    byte[] flight =
        pdf("?type=FLIGHT")
            .andExpect(status().isOk())
            .andExpect(content().contentType(MediaType.APPLICATION_PDF))
            .andExpect(
                header()
                    .string(
                        HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"" + fileName("-flight") + "\""))
            .andExpect(
                header()
                    .string(
                        HttpHeaders.CACHE_CONTROL,
                        org.hamcrest.Matchers.containsString("no-store")))
            .andReturn()
            .getResponse()
            .getContentAsByteArray();
    try (PDDocument document = Loader.loadPDF(flight)) {
      assertThat(document.getNumberOfPages()).isEqualTo(1);
      assertThat(new PDFTextStripper().getText(document)).contains("7K2M9Q", "HONG / GILDONG");
    }

    byte[] all = pdf("").andReturn().getResponse().getContentAsByteArray();
    try (PDDocument document = Loader.loadPDF(all)) {
      assertThat(document.getNumberOfPages()).isEqualTo(3);
    }
    pdf("?type=VISA").andExpect(status().isBadRequest());
  }

  @Test
  void PDF만_받겠다고_해도_오류는_JSON으로_준다() throws Exception {
    mockMvc
        .perform(
            get("/trips/999999/documents/pdf")
                .header("Authorization", session.bearer())
                .accept(MediaType.APPLICATION_PDF))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("TRIP404_1"));
  }

  @Test
  void 남의_여행이거나_예약이_끝나지_않았으면_없는_여행이다() throws Exception {
    long draft = bookings.trip(session.userId(), "IN_PROGRESS", null, "2026-12-18", 3);
    long mine = tripId;
    for (long id : new long[] {draft, mine}) {
      tripId = id;
      if (id == mine) {
        session = stepUp.verifiedLogin("document-other-" + UUID.randomUUID());
      }
      for (ResultActions result : List.of(list(), pdf(""), resend())) {
        result.andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("TRIP404_1"));
      }
    }
    assertThat(mails()).isZero();
  }

  @Test
  void 확인_중인_예약이면_문서를_주지_않고_메일도_보내지_않는다() throws Exception {
    complete();
    jdbc.update(
        "UPDATE checkouts SET status = 'NEEDS_MANUAL_REVIEW', failure_code = 'CHECKOUT409_6'"
            + " WHERE id = ?",
        tripId);

    list().andExpect(status().isOk()).andExpect(jsonPath("$.result.documents.length()").value(0));
    for (ResultActions result : List.of(pdf(""), resend())) {
      result.andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DOCUMENT409_1"));
    }
    sender.sendDue();
    verify(mailClient, never()).send(any());
    assertThat(mail("status")).isEqualTo("FAILED");
    assertThat(mail("error_code")).isEqualTo("DOCUMENT409_1");
  }

  // ---------------------------------------------------------------- 취소

  @Test
  void 취소하는_중이면_문서를_주지_않고_메일은_나중에_보낸다() throws Exception {
    complete();
    jdbc.update("UPDATE checkouts SET status = 'CANCELLING' WHERE id = ?", tripId);

    list().andExpect(jsonPath("$.result.documents.length()").value(0));
    for (ResultActions result : List.of(pdf(""), resend())) {
      result.andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DOCUMENT409_2"));
    }
    sender.sendDue();
    verify(mailClient, never()).send(any());
    assertThat(mail("status")).isEqualTo("PENDING");
    assertThat(mail("error_code")).isEqualTo("DOCUMENT409_2");
  }

  @Test
  void 확정_메일이_나가기_전에_취소하면_취소_메일만_영수증을_붙여_보낸다() throws Exception {
    complete();
    cancelled();
    cancelled();
    assertThat(mails()).as("확정 메일이 남아 있어도 취소 메일을 적고, 두 번 알려도 한 통이다").isEqualTo(2);

    sender.sendDue();

    ArgumentCaptor<MailClientReqDTO.Mail> sent = ArgumentCaptor.captor();
    verify(mailClient, times(1)).send(sent.capture());
    assertThat(sent.getValue().subject()).contains("예약이 취소됐습니다");
    assertThat(sent.getValue().attachments())
        .extracting(MailClientReqDTO.Attachment::fileName)
        .containsExactly(fileName("-receipt"));
    assertThat(
            jdbc.queryForList(
                "SELECT reason || ' ' || status FROM document_mails WHERE checkout_id = ? ORDER BY id",
                String.class,
                tripId))
        .containsExactly("CONFIRMED FAILED", "CANCELLED SENT");
  }

  @Test
  void 취소한_여행은_영수증만_받을_수_있다() throws Exception {
    cancelled();

    list()
        .andExpect(jsonPath("$.result.documents.length()").value(1))
        .andExpect(jsonPath("$.result.documents[0].type").value("RECEIPT"));
    pdf("").andExpect(status().isOk());
    pdf("?type=RECEIPT").andExpect(status().isOk());
    pdf("?type=FLIGHT")
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("DOCUMENT409_3"));
  }

  /** 1만 원을 떼고 취소했다. */
  private void cancelled() {
    jdbc.update(
        "UPDATE checkouts SET status = 'CANCELLED', cancel_requested_at = now(), cancel_agreed_refund"
            + " = 490000, refunded_amount = 490000, cancelled_at = now() WHERE id = ?",
        tripId);
    transaction.executeWithoutResult(
        tx -> events.publishEvent(new CheckoutCancelledEvent(tripId, session.userId())));
  }

  // ---------------------------------------------------------------- 확정 메일

  @Test
  void 완료되면_가입_이메일로_문서_셋을_붙여_한_통만_보낸다() throws Exception {
    complete();
    complete();
    assertThat(mails()).as("같은 주문의 완료를 두 번 알려도 한 통이다").isEqualTo(1);
    list().andExpect(jsonPath("$.result.mail.status").value("PENDING"));

    sender.sendDue();
    sender.sendDue();

    ArgumentCaptor<MailClientReqDTO.Mail> sent = ArgumentCaptor.captor();
    verify(mailClient, times(1)).send(sent.capture());
    assertThat(sent.getValue().to()).isEqualTo(sub + "@example.com");
    assertThat(sent.getValue().attachments())
        .extracting(MailClientReqDTO.Attachment::fileName)
        .containsExactly(fileName("-receipt"), fileName("-flight"), fileName("-stay"));
    list()
        .andExpect(jsonPath("$.result.mail.status").value("SENT"))
        .andExpect(jsonPath("$.result.mail.sentAt").value("2026-12-01T00:00:00Z"));
    assertThat(mail("provider_message_id")).isEqualTo("m-1");
  }

  @Test
  void 읽지_못하는_메일은_미루고_나머지는_보낸다() {
    long other = bookings.trip(session.userId(), "COMPLETED", null, "2026-12-18", 3);
    jdbc.update(
        """
        INSERT INTO document_mails (checkout_id, user_id, reason, status, attempts,
            next_attempt_at, created_at)
        VALUES (?, ?, 'FROM_NEWER_CORE', 'PENDING', 0, TIMESTAMPTZ '2026-11-30T00:00:00Z', now())
        """,
        other,
        session.userId());
    complete();

    sender.sendDue();

    verify(mailClient, times(1)).send(any());
    assertThat(
            jdbc.queryForList("SELECT reason || ' ' || status FROM document_mails", String.class))
        .containsExactlyInAnyOrder("FROM_NEWER_CORE PENDING", "CONFIRMED SENT");
    assertThat(
            jdbc.queryForObject(
                "SELECT next_attempt_at FROM document_mails WHERE reason = 'FROM_NEWER_CORE'",
                OffsetDateTime.class))
        .as("다음 차례의 앞자리를 차지하지 않게 미룬다")
        .isEqualTo(OffsetDateTime.parse("2026-12-01T00:10:00Z"));
  }

  @Test
  void 주문을_닫는_트랜잭션이_되돌려지면_메일도_남지_않는다() {
    transaction.executeWithoutResult(tx -> {
      events.publishEvent(new CheckoutCompletedEvent(tripId, session.userId()));
      tx.setRollbackOnly();
    });

    assertThat(mails()).isZero();
  }

  @Test
  void mock이면_보냈다고_하지_않는다() throws Exception {
    given(mailClient.send(any())).willReturn(new MailClientResDTO.Accepted("mock-1", false));
    complete();

    sender.sendDue();

    list()
        .andExpect(jsonPath("$.result.mail.status").value("SIMULATED"))
        .andExpect(jsonPath("$.result.mail.sentAt").isEmpty());
  }

  @Test
  void 지금_보낼_수_없으면_간격을_늘려_다시_보내고_끝내_안_되면_포기한다() throws Exception {
    given(mailClient.send(any()))
        .willThrow(new GeneralException(DocumentErrorCode.MAIL_UNAVAILABLE));
    complete();

    sender.sendDue();
    int calls = 1;
    for (Duration wait : DocumentMailStore.BACKOFF) {
      assertThat(mail("status")).isEqualTo("PENDING");
      clock.advance(wait.minusSeconds(1));
      sender.sendDue();
      verify(mailClient, times(calls)).send(any());
      clock.advance(Duration.ofSeconds(1));
      sender.sendDue();
      verify(mailClient, times(++calls)).send(any());
    }

    assertThat(mail("status")).isEqualTo("FAILED");
    assertThat(mail("error_code")).isEqualTo("DOCUMENT503_1");
  }

  @Test
  void 발송_서비스가_메일을_거절하면_다시_보내지_않는다() throws Exception {
    given(mailClient.send(any())).willThrow(new GeneralException(DocumentErrorCode.MAIL_REJECTED));
    complete();

    sender.sendDue();

    assertThat(mail("status")).isEqualTo("FAILED");
    assertThat(mail("error_code")).isEqualTo("DOCUMENT502_1");
  }

  @Test
  void 탈퇴한_회원에게는_보내지_않는다() {
    complete();
    jdbc.update("UPDATE users SET withdrawn_at = now() WHERE id = ?", session.userId());

    sender.sendDue();

    verify(mailClient, never()).send(any());
    assertThat(mail("status")).isEqualTo("FAILED");
  }

  @Test
  void 여러_서버가_동시에_집어도_하나만_맡는다() throws Exception {
    complete();
    Long mailId = store.due().getFirst();

    List<Boolean> claimed = together(8, () -> store.claim(mailId).isPresent());

    assertThat(claimed).containsOnlyOnce(true);
  }

  @Test
  void 앞_발송이_남아_있으면_겹쳐_돌지_않고_다음_차례에_보낸다() throws Exception {
    CountDownLatch started = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    given(mailClient.send(any()))
        .willAnswer(invocation -> {
          started.countDown();
          release.await(20, TimeUnit.SECONDS);
          return new MailClientResDTO.Accepted("m-1", true);
        });
    complete();
    Thread slow = Thread.ofVirtual().start(sender::sendDue);
    assertThat(started.await(20, TimeUnit.SECONDS)).isTrue();
    tripId = bookings.trip(session.userId(), "COMPLETED", null, "2026-12-20", 2);
    complete();

    sender.sendDue();
    verify(mailClient, times(1)).send(any());

    release.countDown();
    slow.join();
    sender.sendDue();
    verify(mailClient, times(2)).send(any());
  }

  @Test
  void 보내다_꺼진_메일은_맡은_시간이_지나면_다시_보내고_늦게_온_결과는_적지_않는다() {
    complete();
    Long mailId = store.due().getFirst();
    DocumentMailStore.Claim lost = store.claim(mailId).orElseThrow();
    assertThat(store.due()).isEmpty();

    clock.advance(DocumentMailStore.LEASE);
    DocumentMailStore.Claim second = store.claim(mailId).orElseThrow();
    store.failed(lost, "LATE");
    assertThat(mail("status")).isEqualTo("PENDING");
    store.sent(second, new MailClientResDTO.Accepted("m-2", true));
    store.failed(lost, "LATE");

    assertThat(mail("status")).isEqualTo("SENT");
  }

  // ---------------------------------------------------------------- 출발 전 안내

  private void remind(Timing timing) {
    transaction.executeWithoutResult(tx ->
        events.publishEvent(
            new DepartureReminderEvent(tripId, session.userId(), "도쿄 3박 4일", timing)));
  }

  @Test
  void 안내_메일은_확정서만_붙여_종류마다_한_통_보내고_문서함의_메일_상태를_바꾸지_않는다() throws Exception {
    complete();
    sender.sendDue();
    clock.set(Instant.parse("2026-12-11T00:00:00Z"));
    jdbc.update(
        "UPDATE checkout_travelers SET passport_expires_on = DATE '2027-06-17' WHERE checkout_id = ?",
        tripId);
    remind(Timing.WITHIN_WEEK);
    remind(Timing.WITHIN_WEEK);

    sender.sendDue();

    ArgumentCaptor<MailClientReqDTO.Mail> sent = ArgumentCaptor.captor();
    verify(mailClient, times(2)).send(sent.capture());
    MailClientReqDTO.Mail reminder = sent.getValue();
    assertThat(reminder.subject()).contains("7일 남았습니다");
    assertThat(reminder.text()).contains("6개월 안에 만료되는 여권");
    assertThat(reminder.attachments())
        .extracting(MailClientReqDTO.Attachment::fileName)
        .containsExactly(fileName("-flight"), fileName("-stay"));
    clock.set(ClockOverride.T0); // 로그인 토큰이 유효한 시각으로 되돌려 조회한다
    list()
        .andExpect(jsonPath("$.result.mail.status").value("SENT"))
        .andExpect(jsonPath("$.result.mail.sentAt").value("2026-12-01T00:00:00Z"));
  }

  @Test
  void 입국일부터_6개월_뒤까지_유효한_여권이면_여권_안내를_넣지_않는다() {
    clock.set(Instant.parse("2026-12-11T00:00:00Z"));
    jdbc.update(
        "UPDATE checkout_travelers SET passport_expires_on = DATE '2027-06-18' WHERE checkout_id = ?",
        tripId);
    remind(Timing.WITHIN_WEEK);

    sender.sendDue();

    ArgumentCaptor<MailClientReqDTO.Mail> sent = ArgumentCaptor.captor();
    verify(mailClient).send(sent.capture());
    assertThat(sent.getValue().text()).doesNotContain("여권");
  }

  @Test
  void 안내_메일이_남아_있어도_다시_보내기는_문서_메일을_새로_적는다() throws Exception {
    remind(Timing.TOMORROW);

    resend().andExpect(status().isOk()).andExpect(jsonPath("$.result.status").value("PENDING"));

    assertThat(reasons()).containsExactly("REMIND_DAY PENDING", "RESEND PENDING");
  }

  @Test
  void 취소했거나_이미_떠난_여행이면_안내_메일을_보내지_않는다() {
    remind(Timing.WITHIN_WEEK);
    cancelled();
    sender.sendDue();
    assertThat(reasons()).containsExactly("REMIND_WEEK FAILED", "CANCELLED SENT");

    tripId = bookings.trip(session.userId(), "COMPLETED", null, "2026-12-18", 3);
    remind(Timing.TOMORROW);
    clock.set(Instant.parse("2026-12-17T15:00:00Z")); // 출발하는 날 0시(한국)
    sender.sendDue();
    assertThat(reasons()).containsExactly("REMIND_DAY FAILED");
    assertThat(mail("error_code")).isEqualTo("DOCUMENT409_4");
  }

  private List<String> reasons() {
    return jdbc.queryForList(
        "SELECT reason || ' ' || status FROM document_mails WHERE checkout_id = ? ORDER BY id",
        String.class,
        tripId);
  }

  // ---------------------------------------------------------------- 다시 보내기

  @Test
  void 다시_보내면_새로_보내고_보내는_중에는_늘지_않는다() throws Exception {
    resend().andExpect(status().isOk()).andExpect(jsonPath("$.result.status").value("PENDING"));
    resend().andExpect(status().isOk()).andExpect(jsonPath("$.result.status").value("PENDING"));
    assertThat(mails()).isEqualTo(1);

    sender.sendDue();

    verify(mailClient, times(1)).send(any());
    resend().andExpect(jsonPath("$.result.status").value("PENDING"));
    assertThat(mails()).isEqualTo(2);
  }

  @Test
  void 동시에_눌러도_한_통만_적는다() throws Exception {
    List<Integer> statuses = together(8, () -> resend().andReturn().getResponse().getStatus());

    assertThat(statuses).containsOnly(200);
    assertThat(mails()).isEqualTo(1);
  }

  @Test
  void 하루에_다섯_번까지_다시_보내고_하루가_지나면_다시_된다() throws Exception {
    complete();
    sender.sendDue();
    for (int i = 0; i < DocumentMailStore.RESENDS_PER_DAY; i++) {
      resend().andExpect(status().isOk());
      sender.sendDue();
    }

    resend()
        .andExpect(status().isTooManyRequests())
        .andExpect(jsonPath("$.code").value("DOCUMENT429_1"));

    clock.advance(Duration.ofDays(1));
    session = stepUp.verifiedLogin(sub);
    resend().andExpect(status().isOk());
  }

  @Test
  void 동시에_온_요청이_그사이_보낸_메일을_빼고_세어_한도를_넘기지_않는다() throws Exception {
    for (int i = 1; i < DocumentMailStore.RESENDS_PER_DAY; i++) {
      resend().andExpect(status().isOk());
      sender.sendDue();
    }

    try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
      // 앞 요청이 다섯 번째 메일을 적었고 이미 보내기까지 끝났지만 아직 커밋하지 않았다.
      Future<Integer> late =
          transaction.execute(tx -> {
            userService.lockActiveUser(session.userId());
            jdbc.update(
                """
                INSERT INTO document_mails (checkout_id, user_id, reason, status, attempts,
                    next_attempt_at, created_at, finished_at)
                SELECT checkout_id, user_id, reason, status, attempts,
                    next_attempt_at, created_at, finished_at
                FROM document_mails ORDER BY id DESC LIMIT 1
                """);
            Future<Integer> second =
                executor.submit(() -> resend().andReturn().getResponse().getStatus());
            assertThatThrownBy(() -> second.get(1, TimeUnit.SECONDS))
                .isInstanceOf(TimeoutException.class);
            return second;
          });

      assertThat(late.get(20, TimeUnit.SECONDS)).isEqualTo(429);
    }
    assertThat(mails()).isEqualTo(DocumentMailStore.RESENDS_PER_DAY);
  }

  @Test
  void OpenAPI에_PDF_응답은_파일로_나온다() throws Exception {
    String pdf = "$.paths['/trips/{tripId}/documents/pdf'].get";
    mockMvc
        .perform(get("/v3/api-docs"))
        .andExpect(status().isOk())
        .andExpect(
            jsonPath(pdf + ".responses['200'].content['application/pdf'].schema.format")
                .value("binary"))
        .andExpect(jsonPath(pdf + ".parameters[?(@.name == 'userId')]").isEmpty())
        .andExpect(
            jsonPath("$.components.schemas.TripMail.properties.status.enum.length()").value(4));
  }

  // ---------------------------------------------------------------- 도우미

  /** 주문 엔진이 주문을 완료로 닫을 때 하는 일. */
  private void complete() {
    transaction.executeWithoutResult(
        tx -> events.publishEvent(new CheckoutCompletedEvent(tripId, session.userId())));
  }

  private ResultActions list() throws Exception {
    return mockMvc.perform(get(path("")).header("Authorization", session.bearer()));
  }

  private ResultActions pdf(String query) throws Exception {
    return mockMvc.perform(get(path("/pdf" + query)).header("Authorization", session.bearer()));
  }

  private ResultActions resend() throws Exception {
    return mockMvc.perform(post(path("/mail")).header("Authorization", session.bearer()));
  }

  private String path(String suffix) {
    return "/trips/" + tripId + "/documents" + suffix;
  }

  private String fileName(String suffix) {
    return "trupass-TP-20261130-%04d%s.pdf".formatted(tripId, suffix);
  }

  private int mails() {
    return jdbc.queryForObject("SELECT count(*) FROM document_mails", Integer.class);
  }

  /** 가장 최근 메일의 한 칸. */
  private String mail(String column) {
    return jdbc.queryForObject(
        "SELECT " + column + " FROM document_mails ORDER BY id DESC LIMIT 1", String.class);
  }

  private static <T> List<T> together(int count, Callable<T> task) throws Exception {
    try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
      List<Future<T>> futures = executor.invokeAll(java.util.Collections.nCopies(count, task));
      List<T> results = new java.util.ArrayList<>();
      for (Future<T> future : futures) {
        results.add(future.get());
      }
      return results;
    }
  }
}
