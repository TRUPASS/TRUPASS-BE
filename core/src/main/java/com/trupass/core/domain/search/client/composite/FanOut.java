package com.trupass.core.domain.search.client.composite;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 공급사 여러 곳을 가상 스레드로 동시에 부르고 결과를 공급사 순서대로 이어 붙인다. 한 곳이 실패하면 로그만 남기고 나머지로 진행한다. 모두 실패하면 앞 순서 공급사의 예외를
 * 던진다.
 *
 * <p>기본 공급사(맨 앞)가 실패했는데 나머지 공급사도 아무것도 찾지 못했으면 기본 공급사의 예외를 던진다. 추가 공급사가 빈 결과(분당 한도로 건너뛴 때 · 다루지 않는
 * 노선 포함)를 줬다고 기본 공급사의 장애를 '조건에 맞는 결과 없음'으로 바꾸지 않는다.
 */
final class FanOut {
  private static final Logger log = LoggerFactory.getLogger(FanOut.class);

  private FanOut() {}

  /**
   * @param clients 앞이 기본 공급사. 비어 있으면 안 된다.
   * @param search 공급사 하나를 부른다. 실패하면 예외를 던진다.
   * @param name 로그에 남길 공급사 이름.
   */
  static <C, R> List<R> searchAll(
      List<C> clients, Function<C, List<R>> search, Function<C, String> name) {
    if (clients.size() == 1) {
      return search.apply(clients.getFirst());
    }
    try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
      List<Future<List<R>>> futures =
          clients.stream().map(client -> executor.submit(() -> search.apply(client))).toList();
      List<R> merged = new ArrayList<>();
      RuntimeException firstFailure = null;
      int failures = 0;
      boolean primaryFailed = false;
      for (int i = 0; i < futures.size(); i++) {
        try {
          merged.addAll(futures.get(i).get());
        } catch (ExecutionException e) {
          RuntimeException failure = unwrap(e);
          failures++;
          if (firstFailure == null) {
            firstFailure = failure;
          }
          primaryFailed |= i == 0;
          log.warn(
              "{} search failed, continuing with the other suppliers: {}",
              name.apply(clients.get(i)),
              failure.toString());
        } catch (InterruptedException e) {
          futures.forEach(future -> future.cancel(true));
          Thread.currentThread().interrupt();
          throw new IllegalStateException("search interrupted", e);
        }
      }
      if (failures == futures.size() || (primaryFailed && merged.isEmpty())) {
        throw firstFailure;
      }
      return merged;
    }
  }

  private static RuntimeException unwrap(ExecutionException e) {
    Throwable cause = e.getCause();
    if (cause instanceof RuntimeException runtime) {
      return runtime;
    }
    if (cause instanceof Error error) {
      throw error;
    }
    return new IllegalStateException(cause);
  }
}
