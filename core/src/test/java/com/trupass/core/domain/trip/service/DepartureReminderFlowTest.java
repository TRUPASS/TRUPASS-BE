package com.trupass.core.domain.trip.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

import com.trupass.core.domain.auth.client.GoogleAuthClient;
import com.trupass.core.support.BookedTripTestSupport;
import com.trupass.core.support.ClockOverride;
import com.trupass.core.support.MutableClock;
import com.trupass.core.support.StepUpTestSupport;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/** 출발 전 안내를 언제 누구에게 보내는지. 주문은 행을 직접 넣는다(2026-11-30 23:59 한국 시간에 승인). 메일은 대기열에 적히는 것까지 본다. */
@SpringBootTest(
    properties = {
      "trupass.checkout.resume-enabled=false",
      "trupass.trip.reminder-interval=1d",
      "trupass.documents.mail.send-interval=1d"
    })
@AutoConfigureMockMvc
@Testcontainers
@Import({StepUpTestSupport.class, ClockOverride.class, BookedTripTestSupport.class})
class DepartureReminderFlowTest {

  @Container @ServiceConnection
  static final PostgreSQLContainer postgres =
      new PostgreSQLContainer(
          DockerImageName.parse("pgvector/pgvector:0.8.7-pg18")
              .asCompatibleSubstituteFor("postgres"));

  @Container
  @ServiceConnection(name = "redis")
  static final GenericContainer<?> redis =
      new GenericContainer<>(DockerImageName.parse("redis:8.12.0-alpine")).withExposedPorts(6379);

  private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

  @Autowired MockMvc mockMvc;
  @Autowired JdbcTemplate jdbc;
  @Autowired StepUpTestSupport stepUp;
  @Autowired MutableClock clock;
  @Autowired BookedTripTestSupport bookings;
  @Autowired DepartureReminder reminder;

  @MockitoBean GoogleAuthClient googleAuthClient;

  private StepUpTestSupport.Session session;

  @BeforeEach
  void setUp() throws Exception {
    clock.set(ClockOverride.T0);
    jdbc.update("DELETE FROM checkout_trips");
    session = stepUp.verifiedLogin("reminder-" + UUID.randomUUID());
  }

  @Test
  void 일주일_전과_하루_전에_한_번씩_알림과_메일을_적는다() throws Exception {
    long tripId = bookings.trip(session.userId(), "COMPLETED", null, "2026-12-18", 3);

    remindAt("2026-12-10", 12);
    assertThat(notices(tripId)).as("여드레 전에는 알리지 않는다").isEmpty();

    remindAt("2026-12-11", 9);
    remindAt("2026-12-11", 10);
    remindAt("2026-12-12", 9);
    assertThat(notices(tripId)).containsExactly("DEPARTURE_SOON");
    assertThat(mails(tripId)).containsExactly("REMIND_WEEK");

    remindAt("2026-12-16", 9);
    assertThat(notices(tripId)).hasSize(1);
    remindAt("2026-12-17", 9);
    remindAt("2026-12-18", 9);
    assertThat(notices(tripId)).containsExactly("DEPARTURE_SOON", "DEPARTURE_TOMORROW");
    assertThat(mails(tripId)).containsExactly("REMIND_WEEK", "REMIND_DAY");

    clock.set(ClockOverride.T0); // 로그인 토큰이 유효한 시각으로 되돌려 조회한다
    mockMvc
        .perform(get("/notifications").header("Authorization", session.bearer()))
        .andExpect(jsonPath("$.result.items[0].type").value("DEPARTURE_TOMORROW"))
        .andExpect(jsonPath("$.result.items[0].subject").value("도쿄 3박 4일"))
        .andExpect(jsonPath("$.result.items[0].checkoutId").value(tripId));
  }

  @Test
  void 한국_시간_9시부터_21시_전까지만_알린다() {
    long tripId = bookings.trip(session.userId(), "COMPLETED", null, "2026-12-18", 3);

    clock.set(at("2026-12-17", 9).minusSeconds(1));
    reminder.remindDue();
    remindAt("2026-12-17", 21);
    assertThat(notices(tripId)).isEmpty();

    clock.set(at("2026-12-17", 21).minusSeconds(1));
    reminder.remindDue();
    assertThat(notices(tripId)).containsExactly("DEPARTURE_TOMORROW");
  }

  @Test
  void 일주일_전에_멈춰_있었으면_닷새_전까지는_늦게라도_알린다() {
    long tripId = bookings.trip(session.userId(), "COMPLETED", null, "2026-12-18", 3);

    remindAt("2026-12-14", 9);
    assertThat(notices(tripId)).isEmpty();
    remindAt("2026-12-13", 9);
    assertThat(notices(tripId)).containsExactly("DEPARTURE_SOON");
  }

  @Test
  void 안내할_날이_된_뒤에_예약했으면_그_안내는_건너뛴다() {
    long tripId = bookings.trip(session.userId(), "COMPLETED", null, "2026-12-18", 3);
    approvedAt(tripId, at("2026-12-11", 0));
    remindAt("2026-12-12", 9);
    assertThat(notices(tripId)).isEmpty();

    remindAt("2026-12-17", 9);
    assertThat(notices(tripId)).containsExactly("DEPARTURE_TOMORROW");
  }

  @Test
  void 확정된_여행만_알리고_탈퇴한_회원에게는_알리지_않는다() throws Exception {
    long cancelling = bookings.trip(session.userId(), "CANCELLING", null, "2026-12-18", 3);
    long cancelled = bookings.trip(session.userId(), "CANCELLED", null, "2026-12-18", 3);
    long review =
        bookings.trip(session.userId(), "NEEDS_MANUAL_REVIEW", "CHECKOUT409_6", "2026-12-18", 3);
    long draft = bookings.trip(session.userId(), "DRAFT", null, "2026-12-18", 3);
    StepUpTestSupport.Session gone = stepUp.verifiedLogin("reminder-gone-" + UUID.randomUUID());
    long withdrawn = bookings.trip(gone.userId(), "COMPLETED", null, "2026-12-18", 3);
    jdbc.update("UPDATE users SET withdrawn_at = now() WHERE id = ?", gone.userId());

    remindAt("2026-12-17", 9);

    for (long tripId : new long[] {cancelling, cancelled, review, draft, withdrawn}) {
      assertThat(notices(tripId)).isEmpty();
      assertThat(mails(tripId)).isEmpty();
    }
  }

  private void remindAt(String day, int hour) {
    clock.set(at(day, hour));
    reminder.remindDue();
  }

  private static Instant at(String day, int hour) {
    return LocalDate.parse(day).atTime(LocalTime.of(hour, 0)).atZone(SEOUL).toInstant();
  }

  private void approvedAt(long tripId, Instant at) {
    jdbc.update("UPDATE checkouts SET approved_at = ? WHERE id = ?", Timestamp.from(at), tripId);
  }

  private List<String> notices(long tripId) {
    return jdbc.queryForList(
        "SELECT notification_type FROM notifications WHERE checkout_id = ? ORDER BY id",
        String.class,
        tripId);
  }

  private List<String> mails(long tripId) {
    return jdbc.queryForList(
        "SELECT reason FROM document_mails WHERE checkout_id = ? ORDER BY id",
        String.class,
        tripId);
  }
}
