package com.trupass.core.domain.traveler.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.SQLException;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

class TravelerServiceTest {

  @Test
  void Hibernate가_알려준_제약_이름이_본인_인덱스면_본인_충돌이다() {
    var violation =
        new ConstraintViolationException(
            "could not execute statement",
            new SQLException("duplicate key", "23505"),
            TravelerService.SELF_CONSTRAINT);

    assertThat(TravelerService.isSelfCollision(wrap(violation))).isTrue();
  }

  @Test
  void 제약_이름이_없어도_SQL_오류_메시지에_본인_인덱스가_있으면_본인_충돌이다() {
    var sql =
        new SQLException(
            "ERROR: duplicate key value violates unique constraint \"uk_travelers_user_self\"",
            "23505");

    assertThat(TravelerService.isSelfCollision(wrap(sql))).isTrue();
  }

  @Test
  void 다른_무결성_오류는_본인_충돌이_아니다() {
    var otherUnique =
        new ConstraintViolationException(
            "could not execute statement",
            new SQLException("duplicate key", "23505"),
            "travelers_pkey");
    var notNull =
        new SQLException("null value in column \"family_name\" violates not-null", "23502");

    assertThat(TravelerService.isSelfCollision(wrap(otherUnique))).isFalse();
    assertThat(TravelerService.isSelfCollision(wrap(notNull))).isFalse();
  }

  private static DataIntegrityViolationException wrap(Throwable cause) {
    return new DataIntegrityViolationException("could not execute statement", cause);
  }
}
