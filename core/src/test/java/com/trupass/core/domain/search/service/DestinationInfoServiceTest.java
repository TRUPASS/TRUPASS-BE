package com.trupass.core.domain.search.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.trupass.core.domain.search.client.TravelInfoClient;
import com.trupass.core.domain.search.client.dto.TravelInfoClientResDTO;
import com.trupass.core.domain.search.dto.SearchResDTO;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.Executor;
import org.junit.jupiter.api.Test;

/** 목적지 여행 정보 표의 새로 받기와 조회. 공급원은 가짜이고, 받아 오는 일은 줄을 세워 두었다가 테스트가 직접 돌린다. */
class DestinationInfoServiceTest {
  private static final Instant T0 = Instant.parse("2026-12-01T00:00:00Z");

  private static final List<TravelInfoClientResDTO.AdvisoryRow> ADVISORIES =
      List.of(
          new TravelInfoClientResDTO.AdvisoryRow("TH", "태국", 3, "일부", "송클라 주 남부 말레이시아 접경지역"),
          new TravelInfoClientResDTO.AdvisoryRow("TH", "태국", 2, "일부", "딱 주"),
          new TravelInfoClientResDTO.AdvisoryRow(
              "TH", "태국", 1, "일부", "2.3단계 및 특별여행주의보 발령 지역을 제외한 지역"),
          new TravelInfoClientResDTO.AdvisoryRow("JP", "일본", 3, "일부", "후쿠시마 원전 반경 30km 이내"));
  private static final List<TravelInfoClientResDTO.VisaRow> VISAS =
      List.of(
          new TravelInfoClientResDTO.VisaRow("764", "TH", "태국", "90일", ""),
          new TravelInfoClientResDTO.VisaRow("704", "VN", "베트남", "15일", ""));

  private final MutableClock clock = new MutableClock(T0);
  private final QueuedExecutor executor = new QueuedExecutor();
  private final FakeClient client = new FakeClient();
  private final DestinationInfoService service =
      new DestinationInfoService(client, clock, executor);

  @Test
  void 키가_없으면_null이고_부르지_않는다() {
    client.configured = false;

    service.warmUp();
    assertThat(service.lookup("TH", "태국")).isNull();

    assertThat(executor.size()).isZero();
    assertThat(client.advisoryCalls).isZero();
    assertThat(client.visaCalls).isZero();
  }

  @Test
  void 국내_목적지는_null이다() {
    loadBoth();

    assertThat(service.lookup("KR", "대한민국")).isNull();
    assertThat(service.lookup(null, null)).isNull();
    assertThat(service.lookup("US", "미국")).isNull();
    assertThat(service.lookup("TH", " ")).isNull();
  }

  @Test
  void 시작할_때_두_표를_미리_불러온다() {
    service.warmUp();

    assertThat(executor.size()).isEqualTo(2);
    executor.runAll();
    assertThat(client.advisoryCalls).isEqualTo(1);
    assertThat(client.visaCalls).isEqualTo(1);
  }

  @Test
  void 처음에는_null을_주고_호출한_스레드에서는_부르지_않는다() {
    assertThat(service.lookup("TH", "태국")).isNull();

    assertThat(client.advisoryCalls).isZero();
    assertThat(client.visaCalls).isZero();
    assertThat(executor.size()).isEqualTo(2);

    executor.runAll();

    assertThat(client.advisoryCalls).isEqualTo(1);
    assertThat(client.visaCalls).isEqualTo(1);
    assertThat(service.lookup("TH", "태국")).isNotNull();
  }

  @Test
  void 불러온_뒤에는_경보와_비자를_함께_준다() {
    loadBoth();

    assertThat(service.lookup("TH", "태국"))
        .isEqualTo(
            new SearchResDTO.DestinationInfo(
                "TH",
                "태국",
                3,
                "여행경보 1단계 여행유의 · 일부 지역 3단계",
                SearchResDTO.AdvisoryTone.INFO,
                90,
                "무비자 90일",
                Instant.parse("2026-12-01T00:00:00Z")));
    assertThat(service.lookup("JP", "일본"))
        .extracting(
            SearchResDTO.DestinationInfo::advisoryLabel, SearchResDTO.DestinationInfo::visaLabel)
        .containsExactly("여행경보 일부 지역 3단계 출국권고", null);
    assertThat(service.lookup("VN", "베트남"))
        .extracting(
            SearchResDTO.DestinationInfo::advisoryLevel,
            SearchResDTO.DestinationInfo::visaFreeDays,
            SearchResDTO.DestinationInfo::visaLabel)
        .containsExactly(null, 45, "무비자 45일");
    assertThat(service.lookup("SG", "싱가포르")).isNull();
  }

  @Test
  void TTL이_지나면_이전_값을_주고_그_표만_다시_불러온다() {
    loadBoth();
    SearchResDTO.DestinationInfo before = service.lookup("TH", "태국");

    clock.advance(Duration.ofHours(6).plusMinutes(1));
    SearchResDTO.DestinationInfo meanwhile = service.lookup("TH", "태국");

    assertThat(meanwhile).isEqualTo(before);
    assertThat(executor.size()).isEqualTo(1);
    executor.runAll();
    assertThat(client.advisoryCalls).isEqualTo(2);
    assertThat(client.visaCalls).isEqualTo(1);
    assertThat(service.lookup("TH", "태국").checkedAt()).isEqualTo(T0);
  }

  @Test
  void 실패하면_이전_값을_주고_간격을_두_배로_늘려_다시_시도한다() {
    loadBoth();
    SearchResDTO.DestinationInfo before = service.lookup("TH", "태국");
    client.failAdvisories = true;

    clock.advance(Duration.ofHours(6));
    service.lookup("TH", "태국");
    executor.runAll();
    assertThat(client.advisoryCalls).isEqualTo(2);
    assertThat(service.lookup("TH", "태국")).isEqualTo(before);

    assertRetriesAfter(Duration.ofMinutes(10), 3);
    assertRetriesAfter(Duration.ofMinutes(20), 4);
    assertRetriesAfter(Duration.ofMinutes(40), 5);

    client.failAdvisories = false;
    assertRetriesAfter(Duration.ofMinutes(80), 6);
    clock.advance(Duration.ofMinutes(10));
    service.lookup("TH", "태국");
    assertThat(executor.size()).as("성공하면 TTL까지 다시 부르지 않는다").isZero();
  }

  @Test
  void 빈_결과면_이전_값을_지킨다() {
    loadBoth();
    SearchResDTO.DestinationInfo before = service.lookup("TH", "태국");
    client.advisories = List.of();
    client.visas = List.of();

    clock.advance(Duration.ofHours(24));
    service.lookup("TH", "태국");
    executor.runAll();

    assertThat(client.advisoryCalls).isEqualTo(2);
    assertThat(client.visaCalls).isEqualTo(2);
    assertThat(service.lookup("TH", "태국")).isEqualTo(before);
    clock.advance(Duration.ofMinutes(9));
    service.lookup("TH", "태국");
    assertThat(executor.size()).isZero();
  }

  @Test
  void 사흘보다_오래된_값은_보이지_않는다() {
    loadBoth();
    client.failAdvisories = true;
    client.failVisas = true;

    clock.advance(Duration.ofDays(3));
    assertThat(service.lookup("TH", "태국")).isNotNull();
    executor.runAll();

    clock.advance(Duration.ofMinutes(1));
    assertThat(service.lookup("TH", "태국")).isNull();
  }

  @Test
  void 같은_표를_동시에_두_번_부르지_않는다() {
    service.lookup("TH", "태국");
    service.lookup("TH", "태국");
    service.warmUp();

    assertThat(executor.size()).isEqualTo(2);
    executor.runAll();
    assertThat(client.advisoryCalls).isEqualTo(1);
    assertThat(client.visaCalls).isEqualTo(1);
  }

  @Test
  void 확인_시각은_더_오래된_표의_시각이다() {
    loadBoth();

    clock.advance(Duration.ofHours(7));
    service.lookup("TH", "태국");
    executor.runAll();

    assertThat(client.advisoryCalls).isEqualTo(2);
    assertThat(service.lookup("TH", "태국").checkedAt()).isEqualTo(T0);
    assertThat(service.lookup("JP", "일본").checkedAt()).isEqualTo(T0.plus(Duration.ofHours(7)));
  }

  private void loadBoth() {
    service.warmUp();
    executor.runAll();
  }

  private void assertRetriesAfter(Duration wait, int expectedAdvisoryCalls) {
    clock.advance(wait.minusSeconds(1));
    service.lookup("TH", "태국");
    assertThat(executor.size()).as("%s 전에는 다시 부르지 않는다", wait).isZero();
    clock.advance(Duration.ofSeconds(1));
    service.lookup("TH", "태국");
    assertThat(executor.size()).isEqualTo(1);
    executor.runAll();
    assertThat(client.advisoryCalls).isEqualTo(expectedAdvisoryCalls);
  }

  private static final class FakeClient implements TravelInfoClient {
    boolean configured = true;
    boolean failAdvisories;
    boolean failVisas;
    List<TravelInfoClientResDTO.AdvisoryRow> advisories = ADVISORIES;
    List<TravelInfoClientResDTO.VisaRow> visas = VISAS;
    int advisoryCalls;
    int visaCalls;

    @Override
    public boolean configured() {
      return configured;
    }

    @Override
    public List<TravelInfoClientResDTO.AdvisoryRow> advisories() {
      advisoryCalls++;
      if (failAdvisories) {
        throw new Unavailable("http 503");
      }
      return advisories;
    }

    @Override
    public List<TravelInfoClientResDTO.VisaRow> entryVisas() {
      visaCalls++;
      if (failVisas) {
        throw new Unavailable("http 503");
      }
      return visas;
    }
  }

  private static final class QueuedExecutor implements Executor {
    private final Queue<Runnable> tasks = new ArrayDeque<>();

    @Override
    public void execute(Runnable task) {
      tasks.add(task);
    }

    int size() {
      return tasks.size();
    }

    void runAll() {
      Runnable task;
      while ((task = tasks.poll()) != null) {
        task.run();
      }
    }
  }

  static final class MutableClock extends Clock {
    private Instant now;

    MutableClock(Instant now) {
      this.now = now;
    }

    void advance(Duration duration) {
      now = now.plus(duration);
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }
  }
}
