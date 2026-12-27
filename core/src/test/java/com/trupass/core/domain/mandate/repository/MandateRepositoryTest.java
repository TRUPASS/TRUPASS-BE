package com.trupass.core.domain.mandate.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.trupass.core.domain.mandate.entity.Mandate;
import com.trupass.core.domain.mandate.entity.enums.ApprovalMode;
import com.trupass.core.domain.mandate.entity.enums.MandateStatus;
import com.trupass.core.domain.mandate.entity.enums.TermType;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/** 결제 권한 테이블(V16)을 실제 Postgres로 본다. 엔티티 매핑, 사용자당 ACTIVE 하나, 서명 요청 한 번만 쓰기. */
@SpringBootTest
@Testcontainers
class MandateRepositoryTest {

  @Container @ServiceConnection
  static final PostgreSQLContainer postgres =
      new PostgreSQLContainer(
          DockerImageName.parse("pgvector/pgvector:0.8.7-pg18")
              .asCompatibleSubstituteFor("postgres"));

  @Container
  @ServiceConnection(name = "redis")
  static final GenericContainer<?> redis =
      new GenericContainer<>(DockerImageName.parse("redis:8.12.0-alpine")).withExposedPorts(6379);

  private static final Instant SIGNED_AT = Instant.parse("2026-11-10T05:07:00Z");

  @Autowired JdbcTemplate jdbc;
  @Autowired MandateRepository repository;

  private long userId;
  private long cardId;

  @BeforeEach
  void setUp() {
    String sub = "mandate-repo-" + System.nanoTime();
    Timestamp now = Timestamp.from(SIGNED_AT);
    userId =
        jdbc.queryForObject(
            """
            INSERT INTO users (google_sub, email, name, created_at, updated_at, last_login_at)
            VALUES (?, ?, '김여행', ?, ?, ?) RETURNING id
            """,
            Long.class,
            sub,
            sub + "@example.com",
            now,
            now,
            now);
    cardId =
        jdbc.queryForObject(
            """
            INSERT INTO payment_methods (user_id, billing_key, card_company, card_type, card_last4,
              status, created_at, updated_at)
            VALUES (?, 'encrypted', '한울카드', 'CREDIT', '4821', 'ACTIVE', ?, ?) RETURNING id
            """,
            Long.class,
            userId,
            now,
            now);
  }

  @Test
  void 서명한_내용을_그대로_저장하고_읽는다() {
    Mandate saved = repository.saveAndFlush(mandate("msr_" + System.nanoTime()));

    Mandate found = repository.findByIdAndUserId(saved.getId(), userId).orElseThrow();
    assertThat(found.getPaymentMethodId()).isEqualTo(cardId);
    assertThat(found.getHolderName()).isEqualTo("김여행");
    assertThat(found.getCardLast4()).isEqualTo("4821");
    assertThat(found.getPerPaymentLimit()).isEqualTo(2_000_000L);
    assertThat(found.isAllowFlight()).isTrue();
    assertThat(found.isAllowExperience()).isFalse();
    assertThat(found.getTermType()).isEqualTo(TermType.ONE_YEAR);
    assertThat(found.getValidUntil()).isEqualTo(LocalDate.parse("2027-11-09"));
    assertThat(found.getApprovalMode()).isEqualTo(ApprovalMode.AUTO_WITHIN_LIMIT);
    assertThat(found.getSignedPayload()).isEqualTo("{\"type\":\"trupass.mandate.v1\"}");
    assertThat(found.getPasskeyId()).isEqualTo(11L);
    assertThat(found.getSignedAt()).isEqualTo(SIGNED_AT);
    assertThat(found.getStatus()).isEqualTo(MandateStatus.ACTIVE);

    assertThat(repository.findByUserIdAndStatus(userId, MandateStatus.ACTIVE))
        .get()
        .extracting(Mandate::getId)
        .isEqualTo(saved.getId());
    assertThat(repository.findByIdAndUserId(saved.getId(), userId + 1_000_000)).isEmpty();
  }

  @Test
  void 사용자마다_ACTIVE_권한은_하나이고_이전_권한을_끝내면_새로_넣을_수_있다() {
    Mandate first = repository.saveAndFlush(mandate("msr_a_" + System.nanoTime()));

    assertThatThrownBy(() -> repository.saveAndFlush(mandate("msr_b_" + System.nanoTime())))
        .isInstanceOf(DataIntegrityViolationException.class);

    first = repository.findById(first.getId()).orElseThrow();
    first.close(LocalDate.parse("2026-12-01"), Instant.parse("2026-12-01T00:00:00Z"));
    repository.saveAndFlush(first);
    repository.saveAndFlush(mandate("msr_c_" + System.nanoTime()));

    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM mandates WHERE user_id = ? AND status = 'ACTIVE'",
                Integer.class,
                userId))
        .isEqualTo(1);
  }

  @Test
  void 같은_서명_요청으로_두_번_저장할_수_없다() {
    String signingRequestId = "msr_" + System.nanoTime();
    Mandate first = repository.saveAndFlush(mandate(signingRequestId));
    first.close(LocalDate.parse("2026-12-01"), Instant.parse("2026-12-01T00:00:00Z"));
    repository.saveAndFlush(first);

    assertThatThrownBy(() -> repository.saveAndFlush(mandate(signingRequestId)))
        .isInstanceOf(DataIntegrityViolationException.class);
  }

  private Mandate mandate(String signingRequestId) {
    return new Mandate(
        userId,
        cardId,
        signingRequestId,
        new Mandate.Terms(
            "김여행",
            "user@example.com",
            "한울카드",
            "4821",
            2_000_000L,
            5_000_000L,
            true,
            true,
            false,
            TermType.ONE_YEAR,
            LocalDate.parse("2026-11-10"),
            LocalDate.parse("2027-11-09"),
            ApprovalMode.AUTO_WITHIN_LIMIT),
        new Mandate.Signature(
            "{\"type\":\"trupass.mandate.v1\"}",
            "{\"id\":\"cred-1\"}",
            11L,
            null,
            "file:///audit/mandates.jsonl#1",
            "a".repeat(64),
            SIGNED_AT));
  }
}
