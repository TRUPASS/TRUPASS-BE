package com.trupass.core.domain.autopayment.service;

import com.trupass.core.domain.autopayment.entity.enums.ResultMailStatus;
import com.trupass.core.domain.autopayment.repository.AutoPaymentRepository;
import com.trupass.core.domain.ops.service.OpsIssue;
import com.trupass.core.domain.ops.service.OpsIssueSource;
import com.trupass.core.domain.user.exception.UserErrorCode;
import java.util.List;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** 끝내 보내지 못한 자동 결제 결과 메일. 탈퇴한 회원에게 보내지 않은 것은 뺀다. 자동으로 끝내지 못한 주문은 checkout이 알린다. */
@Component
class AutoPaymentOpsIssues implements OpsIssueSource {
  private final AutoPaymentRepository repository;

  AutoPaymentOpsIssues(AutoPaymentRepository repository) {
    this.repository = repository;
  }

  @Override
  @Transactional(readOnly = true)
  public List<OpsIssue> open() {
    return repository
        .findByResultMailStatusAndResultMailErrorNotOrderByIdDesc(
            ResultMailStatus.FAILED, UserErrorCode.WITHDRAWN_USER.getCode(), Limit.of(LIMIT))
        .stream()
        .map(a ->
            OpsIssue.of(
                "auto-payment-mail-failed",
                a.getId(),
                a.getCreatedAt(),
                "자동 결제 결과 메일을 보내지 못함: 자동 결제 "
                    + a.getId()
                    + " ("
                    + a.getReason()
                    + ", "
                    + a.getResultMailError()
                    + ")"))
        .toList();
  }
}
