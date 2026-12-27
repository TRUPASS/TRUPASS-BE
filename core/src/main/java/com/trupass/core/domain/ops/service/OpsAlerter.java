package com.trupass.core.domain.ops.service;

import com.trupass.core.domain.ops.client.OpsAlertClient;
import com.trupass.core.domain.ops.client.OpsAlertException;
import com.trupass.core.domain.ops.service.OpsIssue.Level;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;
import java.util.stream.Gatherers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 사람이 확인해야 하는 일을 팀 메신저로 알린다. 도메인마다 {@link OpsIssueSource}로 열려 있는 일을 주고, 아직 알리지 않은 것만 한 글로 묶어 보낸다.
 *
 * <p>보낸 다음에 적는다. 적기 전에 꺼지면 한 번 더 갈 수 있지만 빠지지는 않는다. 보내지 못하면 다음 차례에 다시 보낸다.
 */
@Component
class OpsAlerter {
  private static final Logger log = LoggerFactory.getLogger(OpsAlerter.class);

  /** 한 글에 적는 줄 수. Discord는 2,000자까지 받는다. */
  static final int LINES = 15;

  private final List<OpsIssueSource> sources;
  private final OpsAlertStore store;
  private final OpsAlertClient client;
  private final AtomicBoolean running = new AtomicBoolean();

  OpsAlerter(List<OpsIssueSource> sources, OpsAlertStore store, OpsAlertClient client) {
    this.sources = sources;
    this.store = store;
    this.client = client;
  }

  /** 외부 호출을 하므로 fixedRate로 돌리고, 앞 실행이 남아 있으면 건너뛴다. */
  @Scheduled(
      initialDelayString = "${trupass.ops.alert-interval:5m}",
      fixedRateString = "${trupass.ops.alert-interval:5m}")
  void alertNew() {
    if (!client.enabled() || !running.compareAndSet(false, true)) {
      return;
    }
    try {
      List<OpsIssue> issues = unsent();
      if (issues.isEmpty()) {
        return;
      }
      List<OpsIssue> listed = issues.stream().limit(LINES).toList();
      List<OpsIssue> rest = issues.subList(listed.size(), issues.size());
      // 적지 못한 돈 · 데이터 문제까지 알린 것으로 하면 어느 주문인지 끝내 모른다. 남겨 두고 다음 글에 이어 적는다.
      boolean continued = rest.stream().anyMatch(issue -> issue.level() != Level.MINOR);
      client.send(text(issues.size(), listed, continued));
      store.sent(continued ? listed : issues);
      log.info("ops alert sent: listed={}, issues={}", listed.size(), issues.size());
    } catch (OpsAlertException e) {
      log.warn("ops alert not sent, will retry: {}", e.getMessage());
    } finally {
      running.set(false);
    }
  }

  /** 열려 있는 일 가운데 아직 알리지 않은 것. 급한 것부터 준다. */
  private List<OpsIssue> unsent() {
    return sources.stream()
        .flatMap(source -> open(source).stream())
        .gather(Gatherers.windowFixed(OpsIssueSource.PAGE_SIZE))
        .flatMap(page -> store.unsent(page).stream())
        .sorted(Comparator.comparing(OpsIssue::level))
        .toList();
  }

  /** 한 도메인을 끝까지 읽지 못해도 앞에서 찾은 일과 나머지 도메인은 알린다. */
  private static List<OpsIssue> open(OpsIssueSource source) {
    List<OpsIssue> issues = new ArrayList<>();
    try {
      source.open().forEach(issues::add);
    } catch (RuntimeException e) {
      log.error("ops issues not read: source={}", source.getClass().getSimpleName(), e);
    }
    return issues;
  }

  private static String text(int total, List<OpsIssue> listed, boolean continued) {
    String lines = listed.stream().map(i -> "• " + i.text()).collect(Collectors.joining("\n"));
    int more = total - listed.size();
    return "[Trupass] 확인이 필요한 일 "
        + total
        + "건\n"
        + lines
        + (more > 0 ? "\n외 " + more + "건" : "")
        + (continued ? "은 다음 알림에 이어서 적습니다" : "");
  }
}
