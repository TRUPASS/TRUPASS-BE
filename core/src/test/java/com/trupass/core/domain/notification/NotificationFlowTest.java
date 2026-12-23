package com.trupass.core.domain.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.trupass.core.domain.auth.client.GoogleAuthClient;
import com.trupass.core.domain.checkout.event.CheckoutNoticeEvent;
import com.trupass.core.domain.checkout.event.CheckoutNoticeEvent.Notice;
import com.trupass.core.domain.user.event.UserWithdrawnEvent;
import com.trupass.core.support.BookedTripTestSupport;
import com.trupass.core.support.ClockOverride;
import com.trupass.core.support.MutableClock;
import com.trupass.core.support.StepUpTestSupport;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Import;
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

/** 알림 목록 · 읽음. 알림은 주문 결과 이벤트를 직접 발행해 만든다(주문이 끝나며 생기는 흐름은 {@code CheckoutApiFlowTest}가 본다). */
@SpringBootTest(properties = "trupass.checkout.resume-enabled=false")
@AutoConfigureMockMvc
@Testcontainers
@Import({StepUpTestSupport.class, ClockOverride.class, BookedTripTestSupport.class})
class NotificationFlowTest {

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

  @MockitoBean GoogleAuthClient googleAuthClient;

  private String sub;
  private StepUpTestSupport.Session session;
  private long checkoutId;

  @BeforeEach
  void setUp() throws Exception {
    clock.set(ClockOverride.T0);
    sub = "noti-" + UUID.randomUUID();
    session = stepUp.verifiedLogin(sub);
    checkoutId = bookings.trip(session.userId(), "COMPLETED", null, "2026-12-18", 2);
  }

  @Test
  void 최근_순으로_나눠_읽고_읽지_않은_수를_함께_준다() throws Exception {
    notice(Notice.CONFIRMED);
    notice(Notice.CANCELLATION_REJECTED);
    clock.advance(Duration.ofMinutes(1));
    notice(Notice.CANCELLED);

    list("?size=2")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.items.length()").value(2))
        .andExpect(jsonPath("$.result.items[0].type").value("BOOKING_CANCELLED"))
        .andExpect(jsonPath("$.result.items[0].subject").value("도쿄 여행"))
        .andExpect(jsonPath("$.result.items[0].checkoutId").value(checkoutId))
        .andExpect(jsonPath("$.result.items[0].createdAt").value("2026-12-01T00:01:00Z"))
        .andExpect(jsonPath("$.result.items[0].read").value(false))
        .andExpect(jsonPath("$.result.unreadCount").value(3));
    list("?size=2&before=" + idOf("CANCELLATION_REJECTED"))
        .andExpect(jsonPath("$.result.items.length()").value(1))
        .andExpect(jsonPath("$.result.items[0].type").value("BOOKING_CONFIRMED"))
        .andExpect(jsonPath("$.result.nextBefore").isEmpty());
    list("?size=51")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("COMMON400_1"));
  }

  @Test
  void 본_알림까지만_읽음이_되고_남의_알림은_건드리지_않는다() throws Exception {
    notice(Notice.CONFIRMED);
    notice(Notice.UNDER_REVIEW);
    notice(Notice.FAILED);
    long seen = idOf("BOOKING_UNDER_REVIEW");

    StepUpTestSupport.Session mine = session;
    session = stepUp.verifiedLogin("noti-other-" + UUID.randomUUID());
    list("").andExpect(jsonPath("$.result.items.length()").value(0));
    read("{\"upTo\":" + (seen + 100) + "}").andExpect(jsonPath("$.result.unreadCount").value(0));

    session = mine;
    unread().andExpect(jsonPath("$.result.unreadCount").value(3));
    read("{\"upTo\":" + seen + "}")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.unreadCount").value(1));
    list("")
        .andExpect(jsonPath("$.result.items[0].read").value(false))
        .andExpect(jsonPath("$.result.items[1].read").value(true))
        .andExpect(jsonPath("$.result.items[2].read").value(true));
    for (String wrong : new String[] {"{}", "{\"upTo\":0}"}) {
      read(wrong)
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.code").value("COMMON400_1"));
    }
  }

  @Test
  void 주문_결과가_되돌려지면_알림도_남지_않고_탈퇴하면_지운다() throws Exception {
    transaction.executeWithoutResult(tx -> {
      publish(Notice.CONFIRMED);
      tx.setRollbackOnly();
    });
    unread().andExpect(jsonPath("$.result.unreadCount").value(0));

    notice(Notice.CONFIRMED);
    events.publishEvent(new UserWithdrawnEvent(session.userId()));

    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM notifications WHERE user_id = ?",
                Integer.class,
                session.userId()))
        .isZero();
  }

  @Test
  void 로그인하지_않으면_볼_수_없다() throws Exception {
    mockMvc.perform(get("/notifications")).andExpect(status().isUnauthorized());
    mockMvc.perform(get("/notifications/unread-count")).andExpect(status().isUnauthorized());
  }

  private void notice(Notice notice) {
    transaction.executeWithoutResult(tx -> publish(notice));
  }

  private void publish(Notice notice) {
    events.publishEvent(new CheckoutNoticeEvent(checkoutId, session.userId(), "도쿄 여행", notice));
  }

  private long idOf(String type) {
    return jdbc.queryForObject(
        "SELECT id FROM notifications WHERE user_id = ? AND notification_type = ?",
        Long.class,
        session.userId(),
        type);
  }

  private ResultActions list(String query) throws Exception {
    return mockMvc.perform(get("/notifications" + query).header("Authorization", session.bearer()));
  }

  private ResultActions unread() throws Exception {
    return mockMvc.perform(
        get("/notifications/unread-count").header("Authorization", session.bearer()));
  }

  private ResultActions read(String body) throws Exception {
    return mockMvc.perform(
        post("/notifications/read")
            .header("Authorization", session.bearer())
            .contentType(MediaType.APPLICATION_JSON)
            .content(body));
  }
}
