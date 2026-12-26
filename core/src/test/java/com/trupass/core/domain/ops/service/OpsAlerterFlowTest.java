package com.trupass.core.domain.ops.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willDoNothing;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.trupass.core.domain.auth.client.GoogleAuthClient;
import com.trupass.core.domain.ops.client.OpsAlertClient;
import com.trupass.core.domain.ops.client.OpsAlertException;
import com.trupass.core.support.BookedTripTestSupport;
import com.trupass.core.support.ClockOverride;
import com.trupass.core.support.MutableClock;
import com.trupass.core.support.StepUpTestSupport;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/** 운영 알림. 주문 · 결제 차이 · 메일은 행을 직접 넣고, 메신저로 나가는 글을 본다. */
@SpringBootTest(
    properties = {
      "trupass.checkout.resume-enabled=false",
      "trupass.ops.alert-interval=1d",
      "trupass.trip.reminder-interval=1d",
      "trupass.documents.mail.send-interval=1d"
    })
@AutoConfigureMockMvc
@Testcontainers
@Import({StepUpTestSupport.class, ClockOverride.class, BookedTripTestSupport.class})
class OpsAlerterFlowTest {

  @Container @ServiceConnection
  static final PostgreSQLContainer postgres =
      new PostgreSQLContainer(
          DockerImageName.parse("pgvector/pgvector:0.8.7-pg18")
              .asCompatibleSubstituteFor("postgres"));

  @Container
  @ServiceConnection(name = "redis")
  static final GenericContainer<?> redis =
      new GenericContainer<>(DockerImageName.parse("redis:8.12.0-alpine")).withExposedPorts(6379);

  @Autowired OpsAlerter alerter;
  @Autowired JdbcTemplate jdbc;
  @Autowired StepUpTestSupport stepUp;
  @Autowired MutableClock clock;
  @Autowired BookedTripTestSupport bookings;

  @MockitoBean GoogleAuthClient googleAuthClient;
  @MockitoBean OpsAlertClient client;

  /** 한 번에 읽는 수보다 하나 많다. */
  private static final int MANY = OpsIssueSource.PAGE_SIZE + 1;

  private long userId;

  @BeforeEach
  void setUp() throws Exception {
    clock.set(ClockOverride.T0);
    jdbc.update("DELETE FROM ops_alerts");
    jdbc.update("DELETE FROM backup_status");
    jdbc.update("DELETE FROM payment_differences");
    jdbc.update("DELETE FROM document_mails");
    jdbc.update("DELETE FROM auto_payments");
    jdbc.update("UPDATE checkouts SET status = 'COMPLETED'");
    userId = stepUp.verifiedLogin("ops-" + UUID.randomUUID()).userId();
    given(client.enabled()).willReturn(true);
  }

  @Test
  void 확인이_필요한_일을_한_글로_묶어_한_번만_보낸다() {
    long review = trip("NEEDS_MANUAL_REVIEW", "CHECKOUT409_6", "2026-11-30T20:00:00Z");
    long stuck = trip("COMPENSATING", "MERCHANT504_1", "2026-11-30T22:59:59Z");
    long different = trip("COMPLETED", null, "2026-11-30T20:00:00Z");
    difference(different, "2026-11-30T21:00:00Z");
    mail(different, "CONFIRMED", "DOCUMENT502_1");

    alerter.alertNew();
    alerter.alertNew();

    assertThat(sent(1))
        .startsWith("[Trupass] 확인이 필요한 일 4건\n")
        .contains("주문 확인 필요: TP-20261130-%04d (CHECKOUT409_6)".formatted(review))
        .contains("주문이 1시간 넘게 끝나지 않음: TP-20261130-%04d (COMPENSATING)".formatted(stuck))
        .contains("주문 %d, 결제사 결제 500,000 · 환불 500,000, 원장 결제 500,000 · 환불 0".formatted(different))
        .contains("메일을 보내지 못함: 주문 %d, CONFIRMED (DOCUMENT502_1)".formatted(different))
        .doesNotContain("@");
  }

  @Test
  void 정상으로_진행_중이거나_보내지_않기로_한_메일이거나_풀렸거나_막_찾은_차이는_알리지_않는다() {
    trip("IN_PROGRESS", null, "2026-11-30T23:00:01Z");
    long completed = trip("COMPLETED", null, "2026-11-30T20:00:00Z");
    difference(completed, "2026-11-30T21:00:00Z");
    jdbc.update("UPDATE payment_differences SET resolved_at = now()");
    long justFound = trip("COMPLETED", null, "2026-11-30T20:00:00Z");
    difference(justFound, "2026-11-30T21:00:00Z");
    jdbc.update(
        "UPDATE payment_differences SET checked_at = found_at WHERE checkout_id = ?", justFound);
    mail(completed, "CONFIRMED", "DOCUMENT409_3");
    mail(completed, "REMIND_DAY", "DOCUMENT409_4");

    alerter.alertNew();

    verify(client, never()).send(anyString());
  }

  @Test
  void 풀렸다가_다시_생긴_일은_다시_알린다() {
    long tripId = trip("COMPLETED", null, "2026-11-30T20:00:00Z");
    difference(tripId, "2026-11-30T21:00:00Z");
    alerter.alertNew();
    jdbc.update("UPDATE payment_differences SET found_at = TIMESTAMPTZ '2026-11-30T23:00:00Z'");

    alerter.alertNew();

    assertThat(sent(2)).startsWith("[Trupass] 확인이 필요한 일 1건\n");
  }

  @Test
  void 하루_백업이_오래됐거나_백업_컨테이너가_멈추면_한_번_알린다() {
    backup("2026-11-29T21:59:59Z", "2026-11-30T22:59:59Z");

    alerter.alertNew();
    alerter.alertNew();

    assertThat(sent(1))
        .contains("DB 백업이 하루 넘게 성공하지 못함: 마지막 성공 11월 30일 06:59")
        .contains("DB 백업 컨테이너가 멈춤: 마지막 확인 12월 1일 07:59");

    backup(null, "2026-12-01T00:00:00Z");
    alerter.alertNew();
    assertThat(sent(2)).endsWith("확인이 필요한 일 1건\n• DB 백업이 하루 넘게 성공하지 못함: 마지막 성공 없음");
  }

  @Test
  void 하루_백업이_제때_돌면_알리지_않는다() {
    backup("2026-11-29T22:00:00Z", "2026-11-30T23:00:00Z");

    alerter.alertNew();

    verify(client, never()).send(anyString());
  }

  @Test
  void 보내지_못하면_다음_차례에_다시_보낸다() {
    trip("NEEDS_MANUAL_REVIEW", "CHECKOUT409_6", "2026-11-30T20:00:00Z");
    willThrow(new OpsAlertException("status 500")).given(client).send(anyString());
    alerter.alertNew();
    assertThat(jdbc.queryForObject("SELECT count(*) FROM ops_alerts", Long.class)).isZero();

    willDoNothing().given(client).send(anyString());
    alerter.alertNew();
    alerter.alertNew();

    verify(client, times(2)).send(anyString());
  }

  @Test
  void 많으면_앞의_몇_줄만_적고_나머지는_수로_적는다() {
    long tripId = trip("COMPLETED", null, "2026-11-30T20:00:00Z");
    for (int i = 0; i < OpsAlerter.LINES + 3; i++) {
      mail(tripId, "RESEND", "DOCUMENT503_1");
    }

    alerter.alertNew();
    alerter.alertNew();

    assertThat(sent(1)).endsWith("\n외 3건").hasLineCount(OpsAlerter.LINES + 2);
  }

  @Test
  void 메일이_많아도_주문과_결제_차이와_백업을_먼저_적는다() {
    long review = trip("NEEDS_MANUAL_REVIEW", "CHECKOUT409_6", "2026-11-30T20:00:00Z");
    long different = trip("COMPLETED", null, "2026-11-30T20:00:00Z");
    difference(different, "2026-11-30T21:00:00Z");
    backup(null, "2026-12-01T00:00:00Z");
    mails(different);
    autoPaymentMails(MANY);

    alerter.alertNew();
    alerter.alertNew();

    assertThat(sent(1).lines().skip(1).limit(4))
        .satisfiesExactly(
            line -> assertThat(line).endsWith("-%04d (CHECKOUT409_6)".formatted(review)),
            line -> assertThat(line).startsWith("• 결제사와 원장이 다름: 주문 " + different),
            line -> assertThat(line).startsWith("• DB 백업이 하루 넘게 성공하지 못함"),
            line -> assertThat(line).contains("메일을 보내지 못함"));
  }

  @Test
  void 한_번에_읽는_수보다_많아도_종류마다_빠짐없이_알린다() {
    copies(trip("NEEDS_MANUAL_REVIEW", "CHECKOUT409_6", "2026-11-30T20:00:00Z"));
    copies(trip("CANCELLING", null, "2026-11-30T20:00:00Z"));
    long different = trip("COMPLETED", null, "2026-11-30T20:00:00Z");
    copies(different);
    differences(different);
    mails(different);
    autoPaymentMails(MANY);

    alerter.alertNew();
    assertThat(sent(1)).startsWith("[Trupass] 확인이 필요한 일 " + 5 * MANY + "건\n");

    // 돈 문제는 한 글에 적은 만큼만 알린 것으로 한다. 다 적을 때까지 이어진다.
    int alerts = Math.ceilDiv(3 * MANY, OpsAlerter.LINES);
    for (int i = 0; i < alerts; i++) {
      alerter.alertNew();
    }

    verify(client, times(alerts)).send(anyString());
    assertThat(alerted())
        .isEqualTo(
            Map.of(
                "checkout-review", MANY,
                "checkout-stuck", MANY,
                "payment-difference", MANY,
                "mail-failed", MANY,
                "auto-payment-mail-failed", MANY));
  }

  @Test
  void 먼저_만든_메일이_나중에_실패해도_이미_알린_일들에_가려지지_않는다() {
    long tripId = trip("COMPLETED", null, "2026-11-30T20:00:00Z");
    mail(tripId, "CONFIRMED", "DOCUMENT503_1");
    long older = jdbc.queryForObject("SELECT id FROM document_mails", Long.class);
    jdbc.update("UPDATE document_mails SET status = 'PENDING' WHERE id = ?", older);
    mails(tripId);
    alerter.alertNew();

    jdbc.update("UPDATE document_mails SET status = 'FAILED' WHERE id = ?", older);
    alerter.alertNew();

    assertThat(sent(2))
        .isEqualTo(
            "[Trupass] 확인이 필요한 일 1건\n• 메일을 보내지 못함: 주문 " + tripId + ", CONFIRMED (DOCUMENT503_1)");
  }

  @Test
  void 이_버전이_모르는_값이_적힌_메일이_있어도_함께_알린다() {
    long tripId = trip("COMPLETED", null, "2026-11-30T20:00:00Z");
    mail(tripId, "FROM_NEWER_CORE", "DOCUMENT503_1");
    mail(tripId, "RESEND", "DOCUMENT503_1");
    autoPaymentMails(2);
    jdbc.update(
        """
        UPDATE auto_payments SET status = 'NEWER_STATUS', reason = 'NEWER_REASON',
            charge = 'NEWER_CHARGE' WHERE id = (SELECT min(id) FROM auto_payments)
        """);

    alerter.alertNew();

    assertThat(sent(1))
        .startsWith("[Trupass] 확인이 필요한 일 4건\n")
        .contains(
            "메일을 보내지 못함: 주문 %d, FROM_NEWER_CORE (DOCUMENT503_1)".formatted(tripId),
            "메일을 보내지 못함: 주문 %d, RESEND (DOCUMENT503_1)".formatted(tripId),
            "(NEWER_REASON, DOCUMENT503_1)",
            "(QUOTE_FAILED, DOCUMENT503_1)");
  }

  @Test
  void 보낼_곳이_없으면_아무것도_하지_않는다() {
    given(client.enabled()).willReturn(false);
    trip("NEEDS_MANUAL_REVIEW", "CHECKOUT409_6", "2026-11-30T20:00:00Z");

    alerter.alertNew();

    verify(client, atLeast(1)).enabled();
    verify(client, never()).send(anyString());
    assertThat(jdbc.queryForObject("SELECT count(*) FROM ops_alerts", Long.class)).isZero();
  }

  /** 보낸 글이 {@code times}개인지 보고 마지막 글을 준다. */
  private String sent(int times) {
    ArgumentCaptor<String> text = ArgumentCaptor.captor();
    verify(client, times(times)).send(text.capture());
    return text.getValue();
  }

  private long trip(String status, String failureCode, String updatedAt) {
    long id = bookings.trip(userId, status, failureCode, "2026-12-18", 3);
    jdbc.update("UPDATE checkouts SET updated_at = ?::timestamptz WHERE id = ?", updatedAt, id);
    return id;
  }

  /** 그 주문까지 {@link #MANY}개가 되게 베낀다. 바뀐 시각이 모두 같다. */
  private void copies(long checkoutId) {
    jdbc.update(
        """
        INSERT INTO checkouts
        SELECT copy.* FROM checkouts c, generate_series(2, ?) n,
            LATERAL jsonb_populate_record(c, jsonb_build_object(
                'id', nextval(pg_get_serial_sequence('checkouts', 'id')),
                'public_id', c.public_id || '-' || n)) copy
        WHERE c.id = ?
        """,
        MANY,
        checkoutId);
  }

  /** 그 주문과 베낀 주문마다 결제 차이를 하나씩 만든다. */
  private void differences(long checkoutId) {
    difference(checkoutId, "2026-11-30T21:00:00Z");
    jdbc.update(
        """
        INSERT INTO payment_differences
        SELECT copy.* FROM payment_differences d, checkouts c, checkouts o,
            LATERAL jsonb_populate_record(d, jsonb_build_object(
                'id', nextval(pg_get_serial_sequence('payment_differences', 'id')),
                'checkout_id', c.id)) copy
        WHERE d.checkout_id = ? AND o.id = d.checkout_id AND c.id <> o.id
            AND c.user_id = o.user_id AND c.status = o.status
        """,
        checkoutId);
  }

  private void mails(long checkoutId) {
    for (int i = 0; i < MANY; i++) {
      mail(checkoutId, "RESEND", "DOCUMENT503_1");
    }
  }

  private void autoPaymentMails(int count) {
    jdbc.update(
        """
        WITH search AS (
          INSERT INTO searches (user_id, latest_version_no, created_at, updated_at)
          VALUES (?, 1, now(), now()) RETURNING id, user_id)
        INSERT INTO auto_payments (user_id, search_id, search_version_no, status, reason, charge,
            traveler_ids, personal_info_agreed_at, result_mail_status, result_mail_error,
            created_at, updated_at)
        SELECT user_id, id, n, 'SKIPPED', 'QUOTE_FAILED', 'NONE', '{}', now(), 'FAILED',
            'DOCUMENT503_1', now(), now()
        FROM search, generate_series(1, ?) n
        """,
        userId,
        count);
  }

  /** 알렸다고 적은 일의 종류별 수. */
  private Map<String, Integer> alerted() {
    return jdbc
        .queryForList("SELECT split_part(issue_key, ':', 1) FROM ops_alerts", String.class)
        .stream()
        .collect(Collectors.toMap(kind -> kind, kind -> 1, Integer::sum));
  }

  private void backup(String lastSuccessAt, String checkedAt) {
    jdbc.update("DELETE FROM backup_status");
    jdbc.update(
        "INSERT INTO backup_status VALUES ('daily', ?::timestamptz, ?::timestamptz)",
        lastSuccessAt,
        checkedAt);
  }

  private void difference(long checkoutId, String foundAt) {
    jdbc.update(
        """
        INSERT INTO payment_differences (checkout_id, provider, day, payment_ids, pg_paid,
            pg_refunded, ledger_paid, ledger_refunded, found_at, checked_at)
        VALUES (?, 'mock', DATE '2026-11-30', ARRAY['pay_1'], 500000, 500000, 500000, 0,
            ?::timestamptz, now())
        """,
        checkoutId,
        foundAt);
  }

  private void mail(long checkoutId, String reason, String errorCode) {
    jdbc.update(
        """
        INSERT INTO document_mails (checkout_id, user_id, reason, status, attempts,
            next_attempt_at, error_code, created_at, finished_at)
        VALUES (?, ?, ?, 'FAILED', 1, now(), ?, now(), now())
        """,
        checkoutId,
        userId,
        reason,
        errorCode);
  }
}
