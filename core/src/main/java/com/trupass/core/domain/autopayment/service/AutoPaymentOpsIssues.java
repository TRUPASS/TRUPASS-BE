package com.trupass.core.domain.autopayment.service;

import com.trupass.core.domain.autopayment.repository.AutoPaymentRepository;
import com.trupass.core.domain.autopayment.repository.AutoPaymentRepository.FailedResultMail;
import com.trupass.core.domain.ops.service.OpsIssue;
import com.trupass.core.domain.ops.service.OpsIssue.Level;
import com.trupass.core.domain.ops.service.OpsIssueSource;
import com.trupass.core.domain.user.exception.UserErrorCode;
import java.util.stream.Stream;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Component;

/** 끝내 보내지 못한 자동 결제 결과 메일. 탈퇴한 회원에게 보내지 않은 것은 뺀다. 자동으로 끝내지 못한 주문은 checkout이 알린다. */
@Component
class AutoPaymentOpsIssues implements OpsIssueSource {
  private final AutoPaymentRepository repository;

  AutoPaymentOpsIssues(AutoPaymentRepository repository) {
    this.repository = repository;
  }

  @Override
  public Stream<OpsIssue> open() {
    return OpsIssueSource.readAll(
            after ->
                repository.findFailedResultMails(
                    UserErrorCode.WITHDRAWN_USER.getCode(), after, Limit.of(PAGE_SIZE)),
            FailedResultMail::id)
        .map(a ->
            OpsIssue.of(
                Level.MINOR,
                "auto-payment-mail-failed",
                a.id(),
                a.createdAt(),
                "자동 결제 결과 메일을 보내지 못함: 자동 결제 "
                    + a.id()
                    + " ("
                    + a.reason()
                    + ", "
                    + a.errorCode()
                    + ")"));
  }
}
