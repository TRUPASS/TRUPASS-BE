package com.trupass.core.domain.document.service;

import com.trupass.core.domain.document.exception.DocumentErrorCode;
import com.trupass.core.domain.document.repository.DocumentMailRepository;
import com.trupass.core.domain.document.repository.DocumentMailRepository.Failed;
import com.trupass.core.domain.ops.service.OpsIssue;
import com.trupass.core.domain.ops.service.OpsIssue.Level;
import com.trupass.core.domain.ops.service.OpsIssueSource;
import com.trupass.core.domain.user.exception.UserErrorCode;
import java.util.List;
import java.util.stream.Stream;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Component;

/** 끝내 보내지 못한 여행 메일. 취소 · 탈퇴처럼 보내지 않기로 한 메일은 뺀다. */
@Component
class MailOpsIssues implements OpsIssueSource {
  private static final List<String> NOT_NEEDED =
      List.of(
          DocumentErrorCode.UNDER_REVIEW.getCode(),
          DocumentErrorCode.CANCELLED.getCode(),
          DocumentErrorCode.REMINDER_TOO_LATE.getCode(),
          UserErrorCode.WITHDRAWN_USER.getCode());

  private final DocumentMailRepository repository;

  MailOpsIssues(DocumentMailRepository repository) {
    this.repository = repository;
  }

  @Override
  public Stream<OpsIssue> open() {
    return OpsIssueSource.readAll(
            after -> repository.findFailed(NOT_NEEDED, after, Limit.of(PAGE_SIZE)), Failed::id)
        .map(m ->
            OpsIssue.of(
                Level.MINOR,
                "mail-failed",
                m.id(),
                m.createdAt(),
                "메일을 보내지 못함: 주문 "
                    + m.checkoutId()
                    + ", "
                    + m.reason()
                    + " ("
                    + m.errorCode()
                    + ")"));
  }
}
