package com.trupass.core.domain.document.repository;

import com.trupass.core.domain.document.entity.DocumentMail;
import com.trupass.core.domain.document.entity.enums.MailReason;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface DocumentMailRepository extends JpaRepository<DocumentMail, Long> {

  /**
   * 보낼 메일을 적는다. 이미 보낼 메일이 있거나, 확정 · 취소 · 출발 전 안내 메일을 적은 적이 있는데 또 같은 메일이면 아무것도 하지 않는다(부분 unique
   * index). 취소 메일과 안내 메일은 다른 메일이 남아 있어도 적는다.
   *
   * @return 새로 적었으면 1, 아니면 0
   */
  @Modifying
  @Query(
      value =
          """
          INSERT INTO document_mails (checkout_id, user_id, reason, status, attempts,
              next_attempt_at, created_at)
          VALUES (:checkoutId, :userId, :reason, 'PENDING', 0, :now, :now)
          ON CONFLICT DO NOTHING
          """,
      nativeQuery = true)
  int enqueue(
      @Param("checkoutId") Long checkoutId,
      @Param("userId") Long userId,
      @Param("reason") String reason,
      @Param("now") Instant now);

  @Query(
      "select m.id from DocumentMail m"
          + " where m.status = com.trupass.core.domain.document.entity.enums.MailStatus.PENDING"
          + " and m.nextAttemptAt <= :now order by m.nextAttemptAt, m.id")
  List<Long> findDue(@Param("now") Instant now, Limit limit);

  /** 끝내 보내지 못한 메일. {@code reason}은 이 버전이 모르는 값이어도 읽도록 글자 그대로 둔다. */
  record Failed(Long id, Long checkoutId, String reason, String errorCode, Instant createdAt) {}

  /** 보내지 못한 메일 중 그 오류가 아닌 것을 {@code after} 다음 번호부터(운영 알림). */
  @Query(
      "select new com.trupass.core.domain.document.repository.DocumentMailRepository$Failed("
          + "m.id, m.checkoutId, cast(m.reason as String), m.errorCode, m.createdAt)"
          + " from DocumentMail m"
          + " where m.status = com.trupass.core.domain.document.entity.enums.MailStatus.FAILED"
          + " and m.errorCode not in :errorCodes and m.id > :after order by m.id")
  List<Failed> findFailed(
      @Param("errorCodes") Collection<String> errorCodes, @Param("after") Long after, Limit limit);

  /** 행을 읽지 않고 다음 차례만 미룬다. 읽지 못하는 행에도 쓴다. */
  @Modifying
  @Query(
      "update DocumentMail m set m.nextAttemptAt = :at where m.id = :id"
          + " and m.status = com.trupass.core.domain.document.entity.enums.MailStatus.PENDING")
  int postpone(@Param("id") Long id, @Param("at") Instant at);

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select m from DocumentMail m where m.id = :id")
  Optional<DocumentMail> findByIdForUpdate(@Param("id") Long id);

  /** 가장 최근 문서 메일. 출발 전 안내는 뺀다. */
  @Query(
      "select m from DocumentMail m where m.checkoutId = :checkoutId"
          + " and m.reason not in :reminders order by m.id desc limit 1")
  Optional<DocumentMail> findLatestDocumentMail(
      @Param("checkoutId") Long checkoutId, @Param("reminders") Collection<MailReason> reminders);

  @Query(
      "select count(m) from DocumentMail m where m.checkoutId = :checkoutId"
          + " and m.reason = com.trupass.core.domain.document.entity.enums.MailReason.RESEND"
          + " and m.createdAt > :since")
  long countResends(@Param("checkoutId") Long checkoutId, @Param("since") Instant since);
}
