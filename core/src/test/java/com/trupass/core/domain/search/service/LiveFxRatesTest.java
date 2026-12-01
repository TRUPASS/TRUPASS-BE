package com.trupass.core.domain.search.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.trupass.core.domain.search.client.FxRateClient;
import com.trupass.core.domain.search.client.dto.FxClientResDTO;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/** 실시간 환율의 갱신·만료·검증. 공급원은 가짜이고 환율표 값은 테스트용 합성 데이터다. 갱신 작업은 큐에 쌓아 두고 테스트가 직접 돌린다. */
class LiveFxRatesTest {
  private static final Instant T = Instant.parse("2026-11-30T16:10:36Z");
  private static final Instant AS_OF = Instant.parse("2026-11-30T00:00:00Z");
  private static final Map<String, BigDecimal> FIXED = Map.of("USD", new BigDecimal("1400"));

  private final MutableClock clock = new MutableClock(T);
  private final QueuedExecutor executor = new QueuedExecutor();

  @Test
  void 시작하면_Frankfurter_환율을_받아_쓴다() {
    FakeClient frankfurter = new FakeClient("FRANKFURTER", () -> table("FRANKFURTER", "1333.43"));
    LiveFxRates rates = live(frankfurter);

    rates.onReady();
    assertThat(executor.size()).isEqualTo(1);
    executor.runAll();

    assertThat(frankfurter.calls).isEqualTo(1);
    assertThat(rates.current().rate("USD")).hasValueSatisfying(is("1333.43"));
    assertThat(rates.current().sources()).containsExactly("FRANKFURTER");
  }

  @Test
  void Frankfurter에_없는_통화는_ExchangeRate_API_값을_쓴다() {
    FakeClient frankfurter = new FakeClient("FRANKFURTER", () -> table("FRANKFURTER", "1333.43"));
    FakeClient er =
        new FakeClient(
            "EXCHANGERATE_API",
            () ->
                Optional.of(
                    new FxClientResDTO.UsdRates(
                        "EXCHANGERATE_API",
                        AS_OF,
                        Map.of(
                            "USD",
                            BigDecimal.ONE,
                            "KRW",
                            new BigDecimal("1334.281525"),
                            "EUR",
                            new BigDecimal("0.914315")),
                        null)));
    LiveFxRates rates = live(frankfurter, er);

    rates.onReady();
    executor.runAll();

    FxSnapshot snapshot = rates.current();
    assertThat(snapshot.rate("USD")).hasValueSatisfying(is("1333.43"));
    // 1334.281525 / 0.914315
    assertThat(snapshot.rate("EUR").orElseThrow())
        .isEqualByComparingTo(
            new BigDecimal("1334.281525").divide(new BigDecimal("0.914315"), FxSnapshot.CROSS));
    assertThat(snapshot.sources()).containsExactly("FRANKFURTER", "EXCHANGERATE_API");
  }

  @Test
  void 둘_다_실패하면_고정_환율을_쓴다() {
    LiveFxRates rates =
        live(
            new FakeClient("FRANKFURTER", Optional::empty),
            new FakeClient("EXCHANGERATE_API", Optional::empty));

    rates.onReady();
    executor.runAll();

    assertThat(rates.current().rate("USD")).hasValueSatisfying(is("1400"));
    assertThat(rates.current().sources()).isEmpty();
  }

  @Test
  void 실패해도_마지막으로_받은_환율을_계속_쓴다() {
    FakeClient frankfurter = new FakeClient("FRANKFURTER", () -> table("FRANKFURTER", "1333.43"));
    LiveFxRates rates = live(frankfurter);
    rates.onReady();
    executor.runAll();

    clock.advance(Duration.ofHours(13));
    frankfurter.next = Optional::empty;
    rates.current();
    executor.runAll();

    assertThat(frankfurter.calls).isEqualTo(2);
    assertThat(rates.current().rate("USD")).hasValueSatisfying(is("1333.43"));
  }

  @Test
  void 받아_둔_환율표도_4일이_지나면_버린다() {
    FakeClient frankfurter = new FakeClient("FRANKFURTER", () -> table("FRANKFURTER", "1333.43"));
    LiveFxRates rates = live(frankfurter);
    rates.onReady();
    executor.runAll();
    frankfurter.next = Optional::empty;

    clock.set(AS_OF.plus(Duration.ofDays(4)).plusSeconds(1));

    assertThat(rates.current().rate("USD")).hasValueSatisfying(is("1400"));
    assertThat(rates.current().sources()).isEmpty();
  }

  @Test
  void 기준일이_4일보다_오래된_환율표는_쓰지_않는다() {
    FakeClient frankfurter =
        new FakeClient(
            "FRANKFURTER",
            () ->
                Optional.of(
                    new FxClientResDTO.UsdRates(
                        "FRANKFURTER",
                        T.minus(Duration.ofDays(5)),
                        Map.of("KRW", new BigDecimal("1333.43")),
                        null)));
    LiveFxRates rates = live(frankfurter);

    rates.onReady();
    executor.runAll();

    assertThat(rates.current().rate("USD")).hasValueSatisfying(is("1400"));
  }

  @Test
  void 고정_환율과_20퍼센트_넘게_다르면_환율표를_버린다() {
    assertThat(usdAfterRefresh("1700")).isEqualByComparingTo("1400");
    assertThat(usdAfterRefresh("1100")).isEqualByComparingTo("1400");
    assertThat(usdAfterRefresh("1680")).isEqualByComparingTo("1680");
  }

  @Test
  void 유효_시간이_지나기_전에는_다시_부르지_않는다() {
    FakeClient frankfurter = new FakeClient("FRANKFURTER", () -> table("FRANKFURTER", "1333.43"));
    LiveFxRates rates = live(frankfurter);
    rates.onReady();
    executor.runAll();

    clock.advance(Duration.ofHours(11));
    rates.current();

    assertThat(executor.size()).isZero();
    assertThat(frankfurter.calls).isEqualTo(1);

    clock.advance(Duration.ofHours(1));
    rates.current();
    assertThat(executor.size()).isEqualTo(1);
  }

  @Test
  void 실패한_공급원은_30분_뒤에_다시_부른다() {
    FakeClient frankfurter = new FakeClient("FRANKFURTER", Optional::empty);
    LiveFxRates rates = live(frankfurter);
    rates.onReady();
    executor.runAll();

    clock.advance(Duration.ofMinutes(29));
    rates.current();
    assertThat(executor.size()).isZero();

    clock.advance(Duration.ofMinutes(1));
    frankfurter.next = () -> table("FRANKFURTER", "1333.43");
    rates.current();
    executor.runAll();

    assertThat(frankfurter.calls).isEqualTo(2);
    assertThat(rates.current().rate("USD")).hasValueSatisfying(is("1333.43"));
  }

  @Test
  void 실패한_공급원만_다시_부른다() {
    FakeClient frankfurter = new FakeClient("FRANKFURTER", () -> table("FRANKFURTER", "1333.43"));
    FakeClient er = new FakeClient("EXCHANGERATE_API", Optional::empty);
    LiveFxRates rates = live(frankfurter, er);
    rates.onReady();
    executor.runAll();

    clock.advance(Duration.ofMinutes(30));
    rates.current();
    executor.runAll();

    assertThat(frankfurter.calls).isEqualTo(1);
    assertThat(er.calls).isEqualTo(2);
  }

  @Test
  void 다음_공급원을_기다리는_동안에도_새로_받은_표를_쓴다() {
    Instant expiry = AS_OF.plus(LiveFxRates.MAX_AGE);
    Instant freshAsOf = expiry.minus(Duration.ofHours(1));
    FakeClient frankfurter = new FakeClient("FRANKFURTER", () -> table("FRANKFURTER", "1333.43"));
    FakeClient er = new FakeClient("EXCHANGERATE_API", Optional::empty);
    LiveFxRates rates = live(frankfurter, er);
    rates.onReady();
    executor.runAll();
    assertThat(rates.current().rate("USD")).hasValueSatisfying(is("1333.43"));

    // 처음 받은 표가 만료되기 직전에 다시 받기 시작한다.
    clock.set(expiry.minus(Duration.ofMinutes(1)));
    frankfurter.next =
        () ->
            Optional.of(
                new FxClientResDTO.UsdRates(
                    "FRANKFURTER",
                    freshAsOf,
                    Map.of("USD", BigDecimal.ONE, "KRW", new BigDecimal("1350")),
                    null));
    BigDecimal[] seen = new BigDecimal[1];
    er.next =
        () -> {
          // 두 번째 공급원을 기다리는 사이 처음 표가 만료된다.
          clock.set(expiry.plusSeconds(1));
          seen[0] = rates.current().rate("USD").orElseThrow();
          return Optional.empty();
        };
    rates.current();
    executor.runAll();

    assertThat(seen[0]).isEqualByComparingTo("1350");
  }

  @Test
  void 받는_중이면_또_부르지_않는다() {
    FakeClient frankfurter = new FakeClient("FRANKFURTER", () -> table("FRANKFURTER", "1333.43"));
    LiveFxRates rates = live(frankfurter);

    rates.refreshIfDue();
    rates.refreshIfDue();
    rates.current();

    assertThat(executor.size()).isEqualTo(1);
    executor.runAll();
    assertThat(frankfurter.calls).isEqualTo(1);
  }

  @Test
  void 끄면_부르지_않고_고정_환율만_쓴다() {
    LiveFxRates rates = live();

    rates.onReady();
    rates.current();

    assertThat(executor.size()).isZero();
    assertThat(rates.current().rate("USD")).hasValueSatisfying(is("1400"));
    assertThat(rates.current().rate("KRW")).hasValueSatisfying(is("1"));
    assertThat(rates.current().rate("JPY")).isEmpty();
  }

  @Test
  void ExchangeRate_API가_종료_시각을_넘기면_쓰지_않는다() {
    Instant eol = T.plus(Duration.ofHours(2));
    FakeClient er =
        new FakeClient(
            "EXCHANGERATE_API",
            () ->
                Optional.of(
                    new FxClientResDTO.UsdRates(
                        "EXCHANGERATE_API",
                        AS_OF,
                        Map.of("USD", BigDecimal.ONE, "KRW", new BigDecimal("1334.281525")),
                        eol)));
    LiveFxRates rates = live(er);
    rates.onReady();
    executor.runAll();
    assertThat(rates.current().rate("USD")).hasValueSatisfying(is("1334.281525"));

    // 종료 시각이 지나면 받아 둔 표도 버린다
    clock.set(eol);
    assertThat(rates.current().rate("USD")).hasValueSatisfying(is("1400"));

    // 이미 종료 시각이 지난 표는 처음부터 받지 않는다
    LiveFxRates late = live(er);
    late.onReady();
    executor.runAll();
    assertThat(late.current().rate("USD")).hasValueSatisfying(is("1400"));
  }

  @Test
  void 공급원이_예외를_던져도_새로_고침은_실패하지_않는다() {
    FakeClient broken =
        new FakeClient(
            "FRANKFURTER",
            () -> {
              throw new IllegalStateException("boom");
            });
    FakeClient er =
        new FakeClient(
            "EXCHANGERATE_API",
            () ->
                Optional.of(
                    new FxClientResDTO.UsdRates(
                        "EXCHANGERATE_API",
                        AS_OF,
                        Map.of("USD", BigDecimal.ONE, "KRW", new BigDecimal("1334.281525")),
                        null)));
    LiveFxRates rates = live(broken, er);

    rates.onReady();
    executor.runAll();

    assertThat(broken.calls).isEqualTo(1);
    assertThat(rates.current().rate("USD")).hasValueSatisfying(is("1334.281525"));

    // 받는 중 표시가 풀려서 30분 뒤에 다시 부른다
    clock.advance(Duration.ofMinutes(30));
    rates.current();
    assertThat(executor.size()).isEqualTo(1);
  }

  private BigDecimal usdAfterRefresh(String krw) {
    LiveFxRates rates = live(new FakeClient("FRANKFURTER", () -> table("FRANKFURTER", krw)));
    rates.onReady();
    executor.runAll();
    return rates.current().rate("USD").orElseThrow();
  }

  private static Consumer<BigDecimal> is(String expected) {
    return rate -> assertThat(rate).isEqualByComparingTo(expected);
  }

  private LiveFxRates live(FxRateClient... clients) {
    return new LiveFxRates(List.of(clients), FIXED, clock, executor);
  }

  private static Optional<FxClientResDTO.UsdRates> table(String source, String krw) {
    return Optional.of(
        new FxClientResDTO.UsdRates(
            source,
            AS_OF,
            Map.of(
                "USD", BigDecimal.ONE, "KRW", new BigDecimal(krw), "JPY", new BigDecimal("159.58")),
            null));
  }

  private static final class FakeClient implements FxRateClient {
    private final String source;
    private Supplier<Optional<FxClientResDTO.UsdRates>> next;
    private int calls;

    private FakeClient(String source, Supplier<Optional<FxClientResDTO.UsdRates>> next) {
      this.source = source;
      this.next = next;
    }

    @Override
    public String source() {
      return source;
    }

    @Override
    public Optional<FxClientResDTO.UsdRates> latest() {
      calls++;
      return next.get();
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

    void set(Instant instant) {
      now = instant;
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
