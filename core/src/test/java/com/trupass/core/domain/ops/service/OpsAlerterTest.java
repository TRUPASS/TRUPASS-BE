package com.trupass.core.domain.ops.service;

import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.trupass.core.domain.ops.client.OpsAlertClient;
import java.time.Instant;
import java.util.List;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;

class OpsAlerterTest {

  @Test
  void 뒤를_읽다_실패해도_앞에서_찾은_일은_알린다() {
    OpsAlertStore store = mock(OpsAlertStore.class);
    given(store.unsent(anyList())).willAnswer(call -> call.getArgument(0));
    OpsAlertClient client = mock(OpsAlertClient.class);
    given(client.enabled()).willReturn(true);
    OpsIssueSource source =
        () ->
            LongStream.rangeClosed(1, OpsIssueSource.PAGE_SIZE + 1)
                .mapToObj(OpsAlerterTest::issueOrFail);

    new OpsAlerter(List.of(source), store, client).alertNew();

    verify(client).send(startsWith("[Trupass] 확인이 필요한 일 " + OpsIssueSource.PAGE_SIZE + "건\n"));
  }

  private static OpsIssue issueOrFail(long id) {
    if (id > OpsIssueSource.PAGE_SIZE) {
      throw new IllegalStateException("다음 묶음을 읽지 못함");
    }
    return OpsIssue.of("test", id, Instant.EPOCH, "일 " + id);
  }
}
