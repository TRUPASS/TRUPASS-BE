package com.trupass.core.domain.autopayment.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import com.trupass.core.domain.autopayment.entity.enums.AutoPaymentReason;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

class AutoPaymentResultMailerTest {
  /** 사용자가 한 일로 끝난 까닭. 메일을 보내지 않는다. */
  private static final Set<AutoPaymentReason> BY_USER =
      EnumSet.of(
          AutoPaymentReason.USER,
          AutoPaymentReason.MAIL_LINK,
          AutoPaymentReason.SEARCH_CANCELED,
          AutoPaymentReason.COMBINATION_CHANGED,
          AutoPaymentReason.REVISION_REQUESTED,
          AutoPaymentReason.DIRECT_PAYMENT,
          AutoPaymentReason.WITHDRAWN);

  @Test
  void 메일로_알리는_까닭마다_서로_다른_문장이_있다() {
    Set<String> sentences = new HashSet<>();
    for (AutoPaymentReason reason : EnumSet.complementOf(EnumSet.copyOf(BY_USER))) {
      String sentence = AutoPaymentResultMailer.sentence(reason);
      assertThat(sentence).as(reason.name()).endsWith(".");
      assertThat(sentences.add(sentence)).as(reason.name()).isTrue();
    }
  }

  @Test
  void 사용자가_멈춘_것은_메일_문장이_없다() {
    for (AutoPaymentReason reason : BY_USER) {
      assertThatIllegalArgumentException()
          .isThrownBy(() -> AutoPaymentResultMailer.sentence(reason));
    }
  }
}
