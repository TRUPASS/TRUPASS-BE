package com.trupass.core.domain.ops.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

import com.trupass.core.domain.ops.client.OpsAlertClient;
import com.trupass.core.domain.ops.service.OpsIssue.Level;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.LongStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class OpsAlerterTest {
  private static final int LINES = OpsAlerter.LINES;

  private final OpsAlertStore store = mock(OpsAlertStore.class);
  private final OpsAlertClient client = mock(OpsAlertClient.class);
  private final Set<OpsIssue> marked = new HashSet<>();
  private final List<String> sent = new ArrayList<>();

  @BeforeEach
  void setUp() {
    given(client.enabled()).willReturn(true);
    doAnswer(call -> sent.add(call.getArgument(0))).when(client).send(anyString());
    given(store.unsent(anyList()))
        .willAnswer(call ->
            call.<List<OpsIssue>>getArgument(0).stream()
                .filter(issue -> !marked.contains(issue))
                .toList());
    doAnswer(call -> marked.addAll(call.getArgument(0))).when(store).sent(anyList());
  }

  @ParameterizedTest
  @ValueSource(ints = {30, OpsIssueSource.PAGE_SIZE, OpsIssueSource.PAGE_SIZE + 30})
  void 뒤를_읽다_실패해도_앞에서_찾은_일과_나머지_도메인은_알린다(int readable) {
    OpsIssueSource failing =
        () ->
            Stream.concat(
                issues(Level.MINOR, readable),
                Stream.generate(() -> {
                  throw new IllegalStateException("다음 묶음을 읽지 못함");
                }));

    alerter(failing, () -> issues(Level.MONEY, 1)).alertNew();

    assertThat(sent)
        .singleElement()
        .asString()
        .startsWith("[Trupass] 확인이 필요한 일 " + (readable + 1) + "건\n• MONEY 1\n• MINOR 1\n");
  }

  @Test
  void 급한_일부터_적고_같은_급이면_찾은_순서를_지킨다() {
    alerter(
            () -> issues(Level.MINOR, LINES),
            () -> issues(Level.DATA, 1),
            () -> issues(Level.MONEY, 2))
        .alertNew();

    assertThat(sent)
        .singleElement()
        .asString()
        .contains("건\n• MONEY 1\n• MONEY 2\n• DATA 1\n• MINOR 1\n• MINOR 2\n")
        .endsWith("\n외 3건");
  }

  @Test
  void 돈_문제가_한_글에_다_들어가지_않으면_나머지를_다음_글에_이어_적는다() {
    OpsAlerter alerter =
        alerter(() -> issues(Level.MINOR, LINES), () -> issues(Level.MONEY, LINES + 2));

    alerter.alertNew();
    alerter.alertNew();
    alerter.alertNew();

    assertThat(sent).hasSize(2);
    assertThat(sent.getFirst())
        .startsWith("[Trupass] 확인이 필요한 일 " + (2 * LINES + 2) + "건\n• MONEY 1\n")
        .contains("• MONEY " + LINES)
        .doesNotContain("MINOR")
        .endsWith("\n외 " + (LINES + 2) + "건은 다음 알림에 이어서 적습니다");
    assertThat(sent.getLast())
        .startsWith(
            "[Trupass] 확인이 필요한 일 %d건\n• MONEY %d\n• MONEY %d\n• MINOR 1\n"
                .formatted(LINES + 2, LINES + 1, LINES + 2))
        .endsWith("\n외 2건");
  }

  private OpsAlerter alerter(OpsIssueSource... sources) {
    return new OpsAlerter(List.of(sources), store, client);
  }

  private static Stream<OpsIssue> issues(Level level, long count) {
    return LongStream.rangeClosed(1, count)
        .mapToObj(id -> OpsIssue.of(level, level.name(), id, Instant.EPOCH, level + " " + id));
  }
}
