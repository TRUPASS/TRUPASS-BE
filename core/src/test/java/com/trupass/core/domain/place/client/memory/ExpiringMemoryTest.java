package com.trupass.core.domain.place.client.memory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.trupass.core.domain.place.exception.PlaceErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.support.MutableClock;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;

class ExpiringMemoryTest {
  private static final Duration TTL = Duration.ofHours(1);

  private final MutableClock clock = new MutableClock(Instant.parse("2026-12-03T00:00:00Z"));
  private final ExpiringMemory<String, String> memory = new ExpiringMemory<>(clock, 100);
  private final AtomicInteger loads = new AtomicInteger();

  @Test
  void 만료_전에는_기억한_값을_주고_다시_부르지_않는다() {
    assertThat(memory.get("a", counting("first"), value -> TTL)).isEqualTo("first");
    clock.advance(TTL.minusSeconds(1));

    assertThat(memory.get("a", counting("second"), value -> TTL)).isEqualTo("first");
    assertThat(loads).hasValue(1);
  }

  @Test
  void 만료_시각이_되면_다시_부른다() {
    memory.get("a", counting("first"), value -> TTL);
    clock.advance(TTL);

    assertThat(memory.get("a", counting("second"), value -> TTL)).isEqualTo("second");
    assertThat(loads).hasValue(2);
  }

  @Test
  void 열쇠가_다르면_따로_부른다() {
    assertThat(memory.get("a", counting("A"), value -> TTL)).isEqualTo("A");
    assertThat(memory.get("b", counting("B"), value -> TTL)).isEqualTo("B");

    assertThat(loads).hasValue(2);
  }

  @Test
  void 예외는_기억하지_않고_원래_예외_그대로_던진다() {
    GeneralException failure = new GeneralException(PlaceErrorCode.REVIEW_SEARCH_FAILED);

    Throwable thrown =
        catchThrowable(() ->
            memory.get(
                "a",
                () -> {
                  loads.incrementAndGet();
                  throw failure;
                },
                value -> TTL));

    // 감싸지 않은 그 예외다(에러 코드가 그대로다).
    assertThat(thrown).isSameAs(failure);
    assertThat(((GeneralException) thrown).getErrorCode())
        .isEqualTo(PlaceErrorCode.REVIEW_SEARCH_FAILED);
    // 실패는 기억하지 않아 다음 호출이 다시 부른다.
    assertThat(memory.get("a", counting("ok"), value -> TTL)).isEqualTo("ok");
    assertThat(loads).hasValue(2);
  }

  @Test
  void ttl이_0_이하이거나_null이면_기억하지_않는다() {
    assertThat(memory.get("zero", counting("0"), value -> Duration.ZERO)).isEqualTo("0");
    assertThat(memory.get("zero", counting("1"), value -> Duration.ZERO)).isEqualTo("1");
    assertThat(memory.get("minus", counting("0"), value -> Duration.ofSeconds(-1))).isEqualTo("0");
    assertThat(memory.get("minus", counting("1"), value -> Duration.ofSeconds(-1))).isEqualTo("1");
    assertThat(memory.get("null", counting("0"), value -> null)).isEqualTo("0");
    assertThat(memory.get("null", counting("1"), value -> null)).isEqualTo("1");

    assertThat(loads).hasValue(6);
  }

  @Test
  void 값마다_두는_시간을_다르게_줄_수_있다() {
    memory.get("short", counting("s"), value -> Duration.ofMinutes(10));
    memory.get("long", counting("l"), value -> TTL);
    clock.advance(Duration.ofMinutes(10));

    assertThat(memory.get("long", counting("l2"), value -> TTL)).isEqualTo("l");
    assertThat(memory.get("short", counting("s2"), value -> TTL)).isEqualTo("s2");
    assertThat(loads).hasValue(3);
  }

  @Test
  void null은_기억하지_않고_null을_준다() {
    assertThat(memory.get("a", counting(null), value -> TTL)).isNull();
    assertThat(memory.get("a", counting("ok"), value -> TTL)).isEqualTo("ok");

    assertThat(loads).hasValue(2);
  }

  @Test
  void loader는_부른_스레드에서_돈다() {
    AtomicReference<Thread> ranOn = new AtomicReference<>();

    memory.get(
        "a",
        () -> {
          ranOn.set(Thread.currentThread());
          return "v";
        },
        value -> TTL);

    assertThat(ranOn).hasValue(Thread.currentThread());
  }

  @Test
  void 같은_열쇠를_동시에_찾으면_loader는_한_번만_돌고_같이_기다린다() throws Exception {
    CountDownLatch entered = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    Supplier<String> slow =
        () -> {
          loads.incrementAndGet();
          entered.countDown();
          hold(release);
          return "once";
        };
    AtomicReference<Object> first = new AtomicReference<>();
    AtomicReference<Object> second = new AtomicReference<>();
    // ttl이 0이라 기억하지 않는다. 뒤에 온 쪽이 같은 값을 받으려면 진행 중인 조회를 같이 기다리는 수밖에 없다.
    Thread owner = start(first, () -> memory.get("a", slow, value -> Duration.ZERO));
    assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
    Thread waiter = start(second, () -> memory.get("a", slow, value -> Duration.ZERO));
    awaitParked(waiter);

    release.countDown();
    owner.join(5_000);
    waiter.join(5_000);

    assertThat(first).hasValue("once");
    assertThat(second).hasValue("once");
    assertThat(loads).hasValue(1);
  }

  @Test
  void 같이_기다리던_쪽도_원래_예외를_그대로_받는다() throws Exception {
    GeneralException failure = new GeneralException(PlaceErrorCode.SEARCH_TIMEOUT);
    CountDownLatch entered = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    Supplier<String> failing =
        () -> {
          loads.incrementAndGet();
          entered.countDown();
          hold(release);
          throw failure;
        };
    AtomicReference<Object> first = new AtomicReference<>();
    AtomicReference<Object> second = new AtomicReference<>();
    Thread owner = start(first, () -> memory.get("a", failing, value -> TTL));
    assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
    Thread waiter = start(second, () -> memory.get("a", failing, value -> TTL));
    awaitParked(waiter);

    release.countDown();
    owner.join(5_000);
    waiter.join(5_000);

    // CompletionException으로 감싸지 않은 그 예외다.
    assertThat(first.get()).isSameAs(failure);
    assertThat(second.get()).isSameAs(failure);
    assertThat(loads).hasValue(1);
    // 진행 중이던 조회가 끝났으니 다음 호출은 다시 부른다.
    assertThat(memory.get("a", counting("ok"), value -> TTL)).isEqualTo("ok");
    assertThat(loads).hasValue(2);
  }

  @Test
  void 상한에_닿으면_가장_먼저_만료될_것을_지운다() {
    ExpiringMemory<String, String> small = new ExpiringMemory<>(clock, 2);
    small.get("soon", counting("soon"), value -> Duration.ofMinutes(10));
    small.get("late", counting("late"), value -> Duration.ofMinutes(30));

    small.get("mid", counting("mid"), value -> Duration.ofMinutes(20));

    assertThat(loads).hasValue(3);
    // 남은 둘은 다시 부르지 않는다.
    assertThat(small.get("late", counting("x"), value -> TTL)).isEqualTo("late");
    assertThat(small.get("mid", counting("x"), value -> TTL)).isEqualTo("mid");
    assertThat(loads).hasValue(3);
    // 가장 먼저 만료될 것이 지워져 다시 부른다.
    assertThat(small.get("soon", counting("again"), value -> TTL)).isEqualTo("again");
    assertThat(loads).hasValue(4);
  }

  @Test
  void 상한에_닿으면_만료된_것을_먼저_지우고_남은_것은_지우지_않는다() {
    ExpiringMemory<String, String> small = new ExpiringMemory<>(clock, 3);
    small.get("expired", counting("expired"), value -> Duration.ofMinutes(1));
    small.get("soon", counting("soon"), value -> Duration.ofMinutes(10));
    small.get("late", counting("late"), value -> Duration.ofMinutes(30));
    clock.advance(Duration.ofMinutes(2));

    small.get("new", counting("new"), value -> Duration.ofMinutes(5));

    assertThat(loads).hasValue(4);
    // 만료된 것 하나를 지워 자리가 났으므로 아직 쓸 수 있는 것은 그대로 있다.
    assertThat(small.get("soon", counting("x"), value -> TTL)).isEqualTo("soon");
    assertThat(small.get("late", counting("x"), value -> TTL)).isEqualTo("late");
    assertThat(small.get("new", counting("x"), value -> TTL)).isEqualTo("new");
    assertThat(loads).hasValue(4);
  }

  @Test
  void 이미_있는_열쇠를_다시_넣을_때는_다른_것을_지우지_않는다() {
    ExpiringMemory<String, String> small = new ExpiringMemory<>(clock, 2);
    small.get("a", counting("a1"), value -> Duration.ofMinutes(1));
    small.get("b", counting("b"), value -> TTL);
    clock.advance(Duration.ofMinutes(1));

    assertThat(small.get("a", counting("a2"), value -> TTL)).isEqualTo("a2");

    assertThat(small.get("b", counting("x"), value -> TTL)).isEqualTo("b");
    assertThat(loads).hasValue(3);
  }

  @Test
  void 상한이_0_이하면_아무것도_기억하지_않는다() {
    ExpiringMemory<String, String> none = new ExpiringMemory<>(clock, 0);

    assertThat(none.get("a", counting("1"), value -> TTL)).isEqualTo("1");
    assertThat(none.get("a", counting("2"), value -> TTL)).isEqualTo("2");
    assertThat(loads).hasValue(2);
  }

  @Test
  void Error도_감싸지_않고_그대로_던진다() {
    AssertionError failure = new AssertionError("boom");

    assertThatThrownBy(() ->
            memory.get(
                "a",
                () -> {
                  throw failure;
                },
                value -> TTL))
        .isSameAs(failure);
  }

  @Test
  void 선언_없이_던진_checked_예외도_그대로_나가고_다음_호출이_멈추지_않는다() throws Exception {
    IOException failure = new IOException("boom");
    Supplier<String> failing =
        () -> {
          loads.incrementAndGet();
          throw ExpiringMemoryTest.<RuntimeException>sneaky(failure);
        };

    assertThat(catchThrowable(() -> memory.get("a", failing, value -> TTL))).isSameAs(failure);

    // 진행 중 표시가 남아 있으면 같은 열쇠의 다음 호출이 끝없이 기다린다. 다른 스레드에서 불러 시간 안에 끝나는지 본다.
    AtomicReference<Object> next = new AtomicReference<>();
    Thread caller = start(next, () -> memory.get("a", counting("ok"), value -> TTL));
    caller.join(5_000);

    assertThat(caller.isAlive()).isFalse();
    assertThat(next).hasValue("ok");
    assertThat(loads).hasValue(2);
  }

  @Test
  void 같이_기다리던_쪽도_선언_없이_던진_checked_예외를_그대로_받는다() throws Exception {
    IOException failure = new IOException("boom");
    CountDownLatch entered = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    Supplier<String> failing =
        () -> {
          loads.incrementAndGet();
          entered.countDown();
          hold(release);
          throw ExpiringMemoryTest.<RuntimeException>sneaky(failure);
        };
    AtomicReference<Object> first = new AtomicReference<>();
    AtomicReference<Object> second = new AtomicReference<>();
    Thread owner = start(first, () -> memory.get("a", failing, value -> TTL));
    assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
    Thread waiter = start(second, () -> memory.get("a", failing, value -> TTL));
    awaitParked(waiter);

    release.countDown();
    owner.join(5_000);
    waiter.join(5_000);

    assertThat(waiter.isAlive()).isFalse();
    assertThat(first.get()).isSameAs(failure);
    assertThat(second.get()).isSameAs(failure);
    assertThat(loads).hasValue(1);
  }

  private Supplier<String> counting(String value) {
    return () -> {
      loads.incrementAndGet();
      return value;
    };
  }

  /** 결과(값 또는 던진 예외)를 담아 두는 스레드를 시작한다. */
  private static Thread start(AtomicReference<Object> result, Supplier<String> call) {
    Thread thread =
        new Thread(() -> {
          try {
            result.set(call.get());
          } catch (Throwable e) {
            result.set(e);
          }
        });
    thread.setDaemon(true);
    thread.start();
    return thread;
  }

  /** checked 예외를 선언 없이 던진다({@code @SneakyThrows}나 Kotlin 구현체가 하는 일). */
  @SuppressWarnings("unchecked")
  private static <E extends Throwable> E sneaky(Throwable failure) throws E {
    throw (E) failure;
  }

  /** 스레드가 진행 중인 조회를 기다리며 멈출 때까지 기다린다. */
  private static void awaitParked(Thread thread) {
    Awaitility.await()
        .atMost(Duration.ofSeconds(5))
        .pollInterval(Duration.ofMillis(5))
        .until(() -> thread.getState() == Thread.State.WAITING);
  }

  /** 래치가 열릴 때까지 loader 안에서 멈춘다. */
  private static void hold(CountDownLatch latch) {
    try {
      assertThat(latch.await(5, TimeUnit.SECONDS)).isTrue();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }
}
