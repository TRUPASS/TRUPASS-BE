package com.trupass.core.domain.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.mockito.BDDMockito.given;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.trupass.core.domain.auth.client.GoogleAuthClient;
import com.trupass.core.domain.auth.client.dto.GoogleAuthClientResDTO;
import java.nio.charset.StandardCharsets;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/** 새 검색 화면의 최근 검색({@code GET /searches}). 검색과 버전은 JDBC로 넣고 실제 DB(Testcontainers)로 읽는다. */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class RecentSearchesTest {

  @Container @ServiceConnection
  static final PostgreSQLContainer postgres =
      new PostgreSQLContainer(
          DockerImageName.parse("pgvector/pgvector:0.8.7-pg18")
              .asCompatibleSubstituteFor("postgres"));

  @Container
  @ServiceConnection(name = "redis")
  static final GenericContainer<?> redis =
      new GenericContainer<>(DockerImageName.parse("redis:8.12.0-alpine")).withExposedPorts(6379);

  private static final Instant T0 = Instant.parse("2026-12-01T00:00:00Z");
  private static final LocalDate DEPARTURE = LocalDate.of(2026, 12, 20);
  private static final LocalDate RETURN = LocalDate.of(2026, 12, 22);

  @Autowired MockMvc mockMvc;
  @Autowired JdbcTemplate jdbc;

  @MockitoBean GoogleAuthClient googleAuthClient;

  @Test
  void 최근에_시작한_검색부터_주고_수정_요청한_검색은_위로_온다() throws Exception {
    String token = accessToken("sub-recent-order");
    long userId = userId("sub-recent-order");
    long old = search(userId);
    version(old, userId, 1, "COMPLETED", hours(1));
    long middle = search(userId);
    version(middle, userId, 1, "COMPLETED", hours(2));
    long latest = search(userId);
    version(latest, userId, 1, "COMPLETED", hours(3));
    // 가장 오래된 검색을 수정 요청으로 다시 찾았다
    version(old, userId, 2, "COMPLETED", hours(4));

    String body =
        recent(token, null)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.result[*].searchId").value(contains(id(old, latest, middle))))
            .andExpect(jsonPath("$.result[*].versionNo").value(contains(2, 1, 1)))
            .andExpect(jsonPath("$.result[0].status").value("COMPLETED"))
            .andExpect(jsonPath("$.result[0].flightSentence").value("다음 달 오사카 2박 3일, 2명"))
            .andExpect(jsonPath("$.result[0].staySentence").value("역 근처"))
            .andExpect(jsonPath("$.result[0].experienceSentence").value(""))
            .andExpect(jsonPath("$.result[0].destinationText").value("오사카"))
            .andExpect(jsonPath("$.result[0].departureDate").value("2026-12-20"))
            .andExpect(jsonPath("$.result[0].returnDate").value("2026-12-22"))
            .andExpect(jsonPath("$.result[0].nights").value(2))
            .andExpect(jsonPath("$.result[0].adultCount").value(2))
            .andReturn()
            .getResponse()
            .getContentAsString(StandardCharsets.UTF_8);
    assertThat(Instant.parse(JsonPath.read(body, "$.result[0].searchedAt"))).isEqualTo(hours(4));
  }

  @Test
  void 시작한_시각이_같으면_나중에_만든_검색이_먼저다() throws Exception {
    String token = accessToken("sub-recent-tie");
    long userId = userId("sub-recent-tie");
    long first = search(userId);
    version(first, userId, 1, "COMPLETED", hours(1));
    long second = search(userId);
    version(second, userId, 1, "COMPLETED", hours(1));

    recent(token, null)
        .andExpect(jsonPath("$.result[*].searchId").value(contains(id(second, first))));
  }

  @Test
  void 기본은_5건이고_limit만큼만_준다() throws Exception {
    String token = accessToken("sub-recent-limit");
    long userId = userId("sub-recent-limit");
    long[] ids = new long[7];
    for (int i = 0; i < ids.length; i++) {
      ids[i] = search(userId);
      version(ids[i], userId, 1, "COMPLETED", hours(i));
    }

    recent(token, null)
        .andExpect(status().isOk())
        .andExpect(
            jsonPath("$.result[*].searchId")
                .value(contains(id(ids[6], ids[5], ids[4], ids[3], ids[2]))));
    recent(token, "2")
        .andExpect(jsonPath("$.result[*].searchId").value(contains(id(ids[6], ids[5]))));
    recent(token, "20")
        .andExpect(
            jsonPath("$.result[*].searchId")
                .value(contains(id(ids[6], ids[5], ids[4], ids[3], ids[2], ids[1], ids[0]))));
  }

  @Test
  void limit이_범위를_벗어나면_400이다() throws Exception {
    String token = accessToken("sub-recent-invalid");

    recent(token, "0")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("COMMON400_1"))
        .andExpect(jsonPath("$.result.limit").isNotEmpty());
    recent(token, "21")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("COMMON400_1"));
    recent(token, "many").andExpect(status().isBadRequest());
  }

  @Test
  void 검색마다_끝났거나_진행_중인_가장_최신_버전을_다시_열_버전으로_준다() throws Exception {
    String token = accessToken("sub-recent-version");
    long userId = userId("sub-recent-version");
    // 완료 v1 + 실패 v2 → v1
    long failedLater = search(userId);
    version(failedLater, userId, 1, "COMPLETED", hours(1));
    version(failedLater, userId, 2, "FAILED", hours(5));
    // 완료 v1 + 취소 v2 + 완료 v3 → v3
    long canceledBetween = search(userId);
    version(canceledBetween, userId, 1, "COMPLETED", hours(2));
    version(canceledBetween, userId, 2, "CANCELED", hours(3));
    version(canceledBetween, userId, 3, "COMPLETED", hours(4));
    // 완료 v1 + 진행 중 v2 → v2
    long running = search(userId);
    version(running, userId, 1, "COMPLETED", hours(6));
    version(running, userId, 2, "IN_PROGRESS", hours(7));

    String body =
        recent(token, null)
            .andExpect(status().isOk())
            .andExpect(
                jsonPath("$.result[*].searchId")
                    .value(contains(id(running, canceledBetween, failedLater))))
            .andExpect(jsonPath("$.result[*].versionNo").value(contains(2, 3, 1)))
            .andExpect(
                jsonPath("$.result[*].status")
                    .value(contains("IN_PROGRESS", "COMPLETED", "COMPLETED")))
            // 문장 해석 전이라 조건 칸이 비어 있다
            .andExpect(jsonPath("$.result[0].flightSentence").value("다음 달 오사카 2박 3일, 2명"))
            .andExpect(jsonPath("$.result[0].destinationText").isEmpty())
            .andExpect(jsonPath("$.result[0].departureDate").isEmpty())
            .andExpect(jsonPath("$.result[0].returnDate").isEmpty())
            .andExpect(jsonPath("$.result[0].nights").isEmpty())
            .andExpect(jsonPath("$.result[0].adultCount").isEmpty())
            .andReturn()
            .getResponse()
            .getContentAsString(StandardCharsets.UTF_8);
    // 검색한 시각은 다시 열 버전을 시작한 시각이다(실패한 v2의 시각이 아니다)
    assertThat(Instant.parse(JsonPath.read(body, "$.result[2].searchedAt"))).isEqualTo(hours(1));
  }

  @Test
  void 실패나_취소만_있는_검색은_빼고_limit을_채운다() throws Exception {
    String token = accessToken("sub-recent-skip");
    long userId = userId("sub-recent-skip");
    long first = search(userId);
    version(first, userId, 1, "COMPLETED", hours(1));
    long second = search(userId);
    version(second, userId, 1, "COMPLETED", hours(2));
    long failed = search(userId);
    version(failed, userId, 1, "FAILED", hours(3));
    version(failed, userId, 2, "FAILED", hours(4));
    long canceled = search(userId);
    version(canceled, userId, 1, "CANCELED", hours(5));

    recent(token, "2")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result[*].searchId").value(contains(id(second, first))));
  }

  @Test
  void 남의_검색은_나오지_않는다() throws Exception {
    String owner = accessToken("sub-recent-owner");
    long ownerId = userId("sub-recent-owner");
    long mine = search(ownerId);
    version(mine, ownerId, 1, "COMPLETED", hours(1));
    String other = accessToken("sub-recent-other");
    long otherId = userId("sub-recent-other");
    long theirs = search(otherId);
    version(theirs, otherId, 1, "COMPLETED", hours(2));
    String nobody = accessToken("sub-recent-nobody");

    recent(owner, null).andExpect(jsonPath("$.result[*].searchId").value(contains(id(mine))));
    recent(other, null).andExpect(jsonPath("$.result[*].searchId").value(contains(id(theirs))));
    recent(nobody, null).andExpect(status().isOk()).andExpect(jsonPath("$.result").value(empty()));
  }

  @Test
  void 로그인하지_않으면_401이다() throws Exception {
    mockMvc.perform(get("/searches")).andExpect(status().isUnauthorized());
  }

  // ---- 가짜 데이터 ----

  private static Instant hours(int hours) {
    return T0.plus(Duration.ofHours(hours));
  }

  /** JSON 숫자는 Integer로 읽히므로 비교할 id도 Integer로 맞춘다. */
  private static Integer[] id(long... ids) {
    Integer[] values = new Integer[ids.length];
    for (int i = 0; i < ids.length; i++) {
      values[i] = Math.toIntExact(ids[i]);
    }
    return values;
  }

  private long userId(String sub) {
    return jdbc.queryForObject("SELECT id FROM users WHERE google_sub = ?", Long.class, sub);
  }

  private long search(long userId) {
    Timestamp now = Timestamp.from(T0);
    return jdbc.queryForObject(
        "INSERT INTO searches (user_id, latest_version_no, created_at, updated_at)"
            + " VALUES (?, 1, ?, ?) RETURNING id",
        Long.class,
        userId,
        now,
        now);
  }

  /** 버전 하나. 진행 중이면 문장 해석 전(조건 칸이 null), 그 밖에는 오사카 2박 2명으로 해석이 끝난 상태다. */
  private void version(
      long searchId, long userId, int versionNo, String status, Instant startedAt) {
    boolean parsed = !"IN_PROGRESS".equals(status);
    jdbc.update(
        """
        INSERT INTO search_versions (search_id, user_id, version_no, status, progress_step,
          flight_sentence, stay_sentence, experience_sentence, destination_city_code,
          destination_text, departure_date, return_date, nights, adult_count, started_at)
        VALUES (?, ?, ?, ?, ?, '다음 달 오사카 2박 3일, 2명', '역 근처', '', ?, ?, ?, ?, ?, ?, ?)
        """,
        searchId,
        userId,
        versionNo,
        status,
        parsed ? "SUMMARY" : "PARSING",
        parsed ? "OSA" : null,
        parsed ? "오사카" : null,
        parsed ? Date.valueOf(DEPARTURE) : null,
        parsed ? Date.valueOf(RETURN) : null,
        parsed ? 2 : null,
        parsed ? 2 : null,
        Timestamp.from(startedAt));
    jdbc.update("UPDATE searches SET latest_version_no = ? WHERE id = ?", versionNo, searchId);
  }

  // ---- 요청 ----

  private ResultActions recent(String token, String limit) throws Exception {
    var request = get("/searches").header("Authorization", "Bearer " + token);
    if (limit != null) {
      request.param("limit", limit);
    }
    return mockMvc.perform(request);
  }

  private String accessToken(String sub) throws Exception {
    given(googleAuthClient.verifyIdToken(sub))
        .willReturn(
            new GoogleAuthClientResDTO.IdToken(sub, sub + "@example.com", true, "여행자", null));
    String login =
        mockMvc
            .perform(
                post("/auth/google")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"idToken\":\"" + sub + "\"}"))
            .andReturn()
            .getResponse()
            .getContentAsString(StandardCharsets.UTF_8);
    return JsonPath.read(login, "$.result.tokens.accessToken");
  }
}
