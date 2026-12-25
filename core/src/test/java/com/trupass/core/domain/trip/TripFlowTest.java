package com.trupass.core.domain.trip;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.trupass.core.domain.auth.client.GoogleAuthClient;
import com.trupass.core.support.BookedTripTestSupport;
import com.trupass.core.support.ClockOverride;
import com.trupass.core.support.MutableClock;
import com.trupass.core.support.StepUpTestSupport;
import java.time.Instant;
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
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * 내 여행 목록 · 상세. 주문은 행을 직접 넣는다(주문해서 여행이 생기는 흐름은 {@code CheckoutApiFlowTest}가 본다). 오늘은 한국 시간
 * 2026-12-01이다.
 */
@SpringBootTest(properties = "trupass.checkout.resume-enabled=false")
@AutoConfigureMockMvc
@Testcontainers
@Import({StepUpTestSupport.class, ClockOverride.class, BookedTripTestSupport.class})
class TripFlowTest {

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

  @MockitoBean GoogleAuthClient googleAuthClient;

  private String sub;
  private StepUpTestSupport.Session session;

  @BeforeEach
  void setUp() throws Exception {
    clock.set(ClockOverride.T0);
    sub = "trip-" + UUID.randomUUID();
    session = stepUp.verifiedLogin(sub);
  }

  @Test
  void 여행이_없으면_빈_목록이다() throws Exception {
    list()
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.upcoming.length()").value(0))
        .andExpect(jsonPath("$.result.past.length()").value(0));
  }

  @Test
  void 다가오는_여행은_빠른_순_지난_여행은_최근_순이고_여행_중이면_다가오는_쪽이다() throws Exception {
    long later = trip("COMPLETED", null, "2027-01-10", 3);
    long sooner = trip("COMPLETED", null, "2026-12-18", 3);
    long ongoing = trip("COMPLETED", null, "2026-11-29", 2);
    long older = trip("COMPLETED", null, "2026-10-01", 2);
    long recent = trip("COMPLETED", null, "2026-11-20", 2);

    String body = body(list());

    assertThat(ids(body, "upcoming")).containsExactly(ongoing, sooner, later);
    assertThat(ids(body, "past")).containsExactly(recent, older);
    assertThat(JsonPath.<List<String>>read(body, "$.result.upcoming[*].phase"))
        .containsExactly("ONGOING", "UPCOMING", "UPCOMING");
    assertThat(JsonPath.<List<Integer>>read(body, "$.result.upcoming[*].daysUntilDeparture"))
        .containsExactly(0, 17, 40);
    assertThat(JsonPath.<String>read(body, "$.result.upcoming[1].title")).isEqualTo("도쿄 3박 4일");
  }

  @Test
  void 날짜는_한국_시간으로_넘어간다() throws Exception {
    trip("COMPLETED", null, "2026-11-29", 2);
    assertThat(ids(body(list()), "upcoming")).as("12월 1일은 여행 마지막 날이다").hasSize(1);

    clock.set(Instant.parse("2026-12-01T15:00:00Z"));
    session = stepUp.verifiedLogin(sub);
    assertThat(ids(body(list()), "past")).as("한국은 12월 2일이 됐다").hasSize(1);
  }

  @Test
  void 예약이_끝난_주문만_나오고_밖에서_결제가_취소된_주문은_확인_중으로_남는다() throws Exception {
    long completed = trip("COMPLETED", null, "2026-12-18", 2);
    long outside = trip("NEEDS_MANUAL_REVIEW", "CHECKOUT409_6", "2026-12-19", 2);
    for (String notBooked : List.of("DRAFT", "COMPENSATED", "IN_PROGRESS")) {
      long id = trip(notBooked, null, "2026-12-20", 2);
      detail(id).andExpect(status().isNotFound());
    }
    long failed = trip("NEEDS_MANUAL_REVIEW", "MERCHANT504_1", "2026-12-20", 2);

    String body = body(list());

    assertThat(ids(body, "upcoming")).containsExactly(completed, outside);
    assertThat(JsonPath.<List<String>>read(body, "$.result.upcoming[*].status"))
        .containsExactly("CONFIRMED", "UNDER_REVIEW");
    detail(failed).andExpect(status().isNotFound());
  }

  @Test
  void 취소한_여행은_따로_나오고_취소하는_중이거나_못_끝낸_여행은_다가오는_쪽에_남는다() throws Exception {
    long cancelling = trip("CANCELLING", null, "2026-12-18", 2);
    long incomplete = trip("NEEDS_MANUAL_REVIEW", "CHECKOUT500_3", "2026-12-19", 2);
    long first = trip("CANCELLED", null, "2026-12-20", 2);
    long second = trip("CANCELLED", null, "2026-11-20", 2);
    cancelledAt(first, "2026-11-30T10:00:00Z");
    cancelledAt(second, "2026-11-30T09:00:00Z");

    String body = body(list());

    assertThat(ids(body, "upcoming")).containsExactly(cancelling, incomplete);
    assertThat(JsonPath.<List<String>>read(body, "$.result.upcoming[*].status"))
        .containsExactly("CANCELLING", "UNDER_REVIEW");
    assertThat(ids(body, "past")).isEmpty();
    assertThat(ids(body, "cancelled")).as("최근에 취소한 순").containsExactly(first, second);
    detail(first)
        .andExpect(jsonPath("$.result.summary.status").value("CANCELLED"))
        .andExpect(jsonPath("$.result.cancellable").value(false))
        .andExpect(jsonPath("$.result.cancellation.refundedAmount").value(480_000))
        .andExpect(jsonPath("$.result.cancellation.feeAmount").value(20_000))
        .andExpect(jsonPath("$.result.cancellation.cancelledAt").value("2026-11-30T10:00:00Z"));
    detail(cancelling)
        .andExpect(jsonPath("$.result.cancellable").value(false))
        .andExpect(jsonPath("$.result.cancellation").isEmpty());
  }

  private void cancelledAt(long id, String at) {
    jdbc.update(
        "UPDATE checkouts SET cancelled_at = ?::timestamptz, refunded_amount = 480000 WHERE id = ?",
        at,
        id);
  }

  @Test
  void 출발_전날까지만_취소할_수_있다() throws Exception {
    long tomorrow = trip("COMPLETED", null, "2026-12-02", 2);
    long today = trip("COMPLETED", null, "2026-12-01", 2);

    detail(tomorrow).andExpect(jsonPath("$.result.cancellable").value(true));
    detail(today).andExpect(jsonPath("$.result.cancellable").value(false));
  }

  @Test
  void 남의_여행은_없는_여행과_같다() throws Exception {
    long mine = trip("COMPLETED", null, "2026-12-18", 2);
    session = stepUp.verifiedLogin("trip-other-" + UUID.randomUUID());

    assertThat(ids(body(list()), "upcoming")).isEmpty();
    detail(mine).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("TRIP404_1"));
  }

  @Test
  void 상세는_일정과_예약번호_추천_장소_수_결제_요약을_준다() throws Exception {
    long id = trip("COMPLETED", null, "2026-12-18", 3);
    long[] search = search(id);
    long recommendation = recommendation(search, 1);
    place(recommendation, 1);
    place(recommendation, 2);

    detail(id)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.summary.orderNo").value("TP-20261130-%04d".formatted(id)))
        .andExpect(jsonPath("$.result.schedule[0].date").value("2026-12-18"))
        .andExpect(jsonPath("$.result.schedule[0].items[0]").value("OUTBOUND_FLIGHT"))
        .andExpect(jsonPath("$.result.schedule[0].items[1]").value("CHECK_IN"))
        .andExpect(jsonPath("$.result.schedule[1].items[0]").value("FREE"))
        .andExpect(jsonPath("$.result.schedule[1].date").value("2026-12-19"))
        .andExpect(jsonPath("$.result.schedule[1].endDate").value("2026-12-20"))
        .andExpect(jsonPath("$.result.schedule[2].items[0]").value("CHECK_OUT"))
        .andExpect(jsonPath("$.result.schedule[2].items[1]").value("INBOUND_FLIGHT"))
        .andExpect(jsonPath("$.result.flight.bookingNo").value("7K2M9Q"))
        .andExpect(jsonPath("$.result.stay.bookingNo").value("2093115512"))
        .andExpect(jsonPath("$.result.places.searchId").value(900))
        .andExpect(jsonPath("$.result.places.versionNo").value(1))
        .andExpect(jsonPath("$.result.places.count").value(2))
        .andExpect(jsonPath("$.result.payment.totalAmount").value(500_000))
        .andExpect(jsonPath("$.result.payment.items.length()").value(2))
        .andExpect(jsonPath("$.result.payment.cardLast4").value("1234"))
        .andExpect(jsonPath("$.result.payment.paidAt").value("2026-11-30T15:00:05Z"));

    // 그 뒤 다른 숙소로 추천을 새로 받았으면 예약한 숙소의 추천이 아니다.
    recommendation(new long[] {search[0], otherStay(search[0])}, 2);
    detail(id).andExpect(jsonPath("$.result.places.count").value(0));
  }

  @Test
  void 확정된_여행의_일정을_캘린더_파일로_받는다() throws Exception {
    long id = trip("COMPLETED", null, "2026-12-18", 3);

    calendar(id)
        .andExpect(status().isOk())
        .andExpect(content().contentType("text/calendar;charset=UTF-8"))
        .andExpect(
            header()
                .string(
                    "Content-Disposition",
                    "attachment; filename=\"trupass-TP-20261130-%04d.ics\"".formatted(id)))
        .andExpect(content().string(startsWith("BEGIN:VCALENDAR\r\n")))
        .andExpect(content().string(containsString("UID:trip-" + id + "-outbound@trupass")));
  }

  @Test
  void 확정되지_않은_여행과_남의_여행은_캘린더에_담을_수_없다() throws Exception {
    for (long id :
        new long[] {
          trip("CANCELLED", null, "2026-12-18", 2),
          trip("CANCELLING", null, "2026-12-18", 2),
          trip("NEEDS_MANUAL_REVIEW", "CHECKOUT409_6", "2026-12-18", 2)
        }) {
      calendar(id)
          .andExpect(status().isConflict())
          .andExpect(jsonPath("$.code").value("TRIP409_1"));
    }
    long mine = trip("COMPLETED", null, "2026-12-18", 2);
    session = stepUp.verifiedLogin("trip-other-" + UUID.randomUUID());
    calendar(mine)
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("TRIP404_1"));
  }

  // ---------------------------------------------------------------- 도우미

  private ResultActions calendar(long id) throws Exception {
    return mockMvc.perform(
        get("/trips/" + id + "/calendar").header("Authorization", session.bearer()));
  }

  private ResultActions list() throws Exception {
    return mockMvc.perform(get("/trips").header("Authorization", session.bearer()));
  }

  private ResultActions detail(long id) throws Exception {
    return mockMvc.perform(get("/trips/" + id).header("Authorization", session.bearer()));
  }

  private static String body(ResultActions result) throws Exception {
    return result.andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
  }

  private static List<Long> ids(String body, String group) {
    return JsonPath.<List<Number>>read(body, "$.result." + group + "[*].tripId").stream()
        .map(Number::longValue)
        .toList();
  }

  private long trip(String status, String failureCode, String start, int nights) {
    return bookings.trip(session.userId(), status, failureCode, start, nights);
  }

  /** 여행이 가리키는 검색 버전과 숙소 행을 만들고, 여행을 그 번호로 바꾼다. {@code [검색 버전, 숙소]}를 돌려준다. */
  private long[] search(long checkoutId) {
    long searchId =
        jdbc.queryForObject(
            "INSERT INTO searches (user_id, latest_version_no, created_at, updated_at)"
                + " VALUES (?, 1, now(), now()) RETURNING id",
            Long.class,
            session.userId());
    long versionId =
        jdbc.queryForObject(
            """
            INSERT INTO search_versions (search_id, user_id, version_no, status, progress_step,
                flight_sentence, stay_sentence, experience_sentence, started_at)
            VALUES (?, ?, 1, 'COMPLETED', 'SUMMARY', 'f', 's', 'e', now()) RETURNING id
            """,
            Long.class,
            searchId,
            session.userId());
    long stayId = otherStay(versionId);
    jdbc.update(
        "UPDATE checkout_trips SET search_version_id = ?, stay_offer_id = ? WHERE checkout_id = ?",
        versionId,
        stayId,
        checkoutId);
    return new long[] {versionId, stayId};
  }

  private long otherStay(long versionId) {
    return jdbc.queryForObject(
        """
        INSERT INTO search_stay_offers (search_version_id, candidate_key, source, hotel_id,
            external_offer_id, hotel_name, nights, price_amount, price_currency, price_krw, fetched_at)
        VALUES (?, ?, 'TEST', 'h', 'o', '호텔', 3, 1, 'KRW', 1, now()) RETURNING id
        """,
        Long.class,
        versionId,
        UUID.randomUUID().toString().substring(0, 8));
  }

  private long recommendation(long[] search, int no) {
    return jdbc.queryForObject(
        """
        INSERT INTO place_recommendations (search_version_id, recommendation_no, stay_offer_id,
            hotel_name, city_code, selected_by, engine, data_release, created_at, review_failures,
            reviews_expire_at)
        VALUES (?, ?, ?, '호텔', 'TYO', 'LLM', 'mock', 'test', now(), 0, now()) RETURNING id
        """,
        Long.class,
        search[0],
        no,
        search[1]);
  }

  private void place(long recommendationId, int no) {
    jdbc.update(
        """
        INSERT INTO place_recommendation_items (recommendation_id, group_key, display_no, name,
            latitude, longitude, distance_meters)
        VALUES (?, 'g', ?, '장소', 35.0, 139.0, 100)
        """,
        recommendationId,
        no);
  }
}
