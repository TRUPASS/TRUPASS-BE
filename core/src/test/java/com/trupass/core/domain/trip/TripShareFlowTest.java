package com.trupass.core.domain.trip;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.trupass.core.domain.auth.client.GoogleAuthClient;
import com.trupass.core.domain.user.event.UserWithdrawnEvent;
import com.trupass.core.support.BookedTripTestSupport;
import com.trupass.core.support.ClockOverride;
import com.trupass.core.support.MutableClock;
import com.trupass.core.support.StepUpTestSupport;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/** 일정 공유 링크. 오늘은 한국 시간 2026-12-01이고, 여행은 12월 18일부터 21일까지다. */
@SpringBootTest(properties = "trupass.checkout.resume-enabled=false")
@AutoConfigureMockMvc
@Testcontainers
@Import({StepUpTestSupport.class, ClockOverride.class, BookedTripTestSupport.class})
class TripShareFlowTest {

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

  private StepUpTestSupport.Session session;
  private long tripId;

  @BeforeEach
  void setUp() throws Exception {
    clock.set(ClockOverride.T0);
    session = stepUp.verifiedLogin("share-" + UUID.randomUUID());
    tripId = bookings.trip(session.userId(), "COMPLETED", null, "2026-12-18", 3);
  }

  @Test
  void 링크를_아는_사람은_로그인하지_않고_일정만_본다() throws Exception {
    String token = share();

    open(token)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.testBooking").value(true))
        .andExpect(jsonPath("$.result.title").value("도쿄 3박 4일"))
        .andExpect(jsonPath("$.result.startDate").value("2026-12-18"))
        .andExpect(jsonPath("$.result.flight.outbound.origin").value("ICN"))
        .andExpect(jsonPath("$.result.stay.checkOut").value("2026-12-21"))
        .andExpect(jsonPath("$.result.schedule[0].items[0]").value("OUTBOUND_FLIGHT"))
        // 예약번호 · 금액 · 카드 · 주문번호 · 인원
        .andExpect(content().string(not(containsString("7K2M9Q"))))
        .andExpect(content().string(not(containsString("2093115512"))))
        .andExpect(content().string(not(containsString("500000"))))
        .andExpect(content().string(not(containsString("1234"))))
        .andExpect(content().string(not(containsString("TP-"))))
        .andExpect(content().string(not(containsString("raveler"))));
  }

  @Test
  void 여행마다_링크는_하나이고_끊으면_바로_닫히고_다시_만들면_바뀐다() throws Exception {
    mine(get(path())).andExpect(status().isOk()).andExpect(jsonPath("$.result.link").isEmpty());
    String first = share();
    assertThat(first).hasSize(43);
    assertThat(share()).as("다시 만들어도 먼저 보낸 링크가 살아 있다").isEqualTo(first);
    mine(get(path()))
        .andExpect(jsonPath("$.result.link.token").value(first))
        .andExpect(jsonPath("$.result.link.openUntil").value("2026-12-28"));

    mine(delete(path())).andExpect(status().isOk());
    mine(delete(path())).andExpect(status().isOk());

    closed(first);
    mine(get(path())).andExpect(jsonPath("$.result.link").isEmpty());
    String second = share();
    assertThat(second).isNotEqualTo(first);
    closed(first);
    open(second).andExpect(status().isOk());
  }

  @Test
  void 여행이_끝나고_7일_뒤까지만_열린다() throws Exception {
    String token = share();

    clock.set(Instant.parse("2026-12-28T14:59:59Z"));
    open(token).andExpect(status().isOk());
    clock.set(Instant.parse("2026-12-28T15:00:00Z"));
    closed(token);
  }

  @Test
  void 취소하거나_확인_중이_되거나_탈퇴하면_닫힌다() throws Exception {
    String token = share();
    for (String status : new String[] {"CANCELLING", "CANCELLED", "NEEDS_MANUAL_REVIEW"}) {
      jdbc.update(
          "UPDATE checkouts SET status = ?, failure_code = 'CHECKOUT409_6' WHERE id = ?",
          status,
          tripId);
      closed(token);
      mine(get(path())).andExpect(status().isOk()).andExpect(jsonPath("$.result.link").isEmpty());
      mine(post(path()))
          .andExpect(status().isConflict())
          .andExpect(jsonPath("$.code").value("TRIP409_2"));
    }
    jdbc.update("UPDATE checkouts SET status = 'COMPLETED' WHERE id = ?", tripId);
    open(token).andExpect(status().isOk());

    transaction.executeWithoutResult(
        tx -> events.publishEvent(new UserWithdrawnEvent(session.userId())));

    closed(token);
  }

  @Test
  void 남의_여행은_공유하거나_끊을_수_없고_없는_링크는_닫힌_링크와_같다() throws Exception {
    String token = share();
    session = stepUp.verifiedLogin("share-other-" + UUID.randomUUID());

    for (MockHttpServletRequestBuilder request :
        new MockHttpServletRequestBuilder[] {get(path()), post(path()), delete(path())}) {
      mine(request)
          .andExpect(status().isNotFound())
          .andExpect(jsonPath("$.code").value("TRIP404_1"));
    }
    open(token).andExpect(status().isOk());
    closed("x");
    closed("A".repeat(43));
    mockMvc.perform(post(path())).andExpect(status().isUnauthorized());
  }

  private String path() {
    return "/trips/" + tripId + "/share";
  }

  private ResultActions mine(MockHttpServletRequestBuilder request) throws Exception {
    return mockMvc.perform(request.header("Authorization", session.bearer()));
  }

  private String share() throws Exception {
    String body =
        mine(post(path()))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return JsonPath.read(body, "$.result.token");
  }

  private ResultActions open(String token) throws Exception {
    return mockMvc.perform(get("/shared-trips/" + token));
  }

  private void closed(String token) throws Exception {
    open(token).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("TRIP404_2"));
  }
}
