package com.trupass.core.domain.search.service;

import com.trupass.core.domain.search.repository.SearchProviderCallRepository;
import com.trupass.core.domain.search.repository.SearchProviderCallRepository.Policy;
import com.trupass.core.global.config.PaidProviderPolicies;
import com.trupass.core.global.config.TrupassProperties;
import java.time.Duration;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 유료 공급사 응답 캐시({@code search_provider_responses})에서 다음 실행 전에 유효기간({@code cache-ttl})이 끝날 행까지 주기적으로
 * 지운다. 새 호출이 없어 저장 때 정리가 돌지 않아도, 서버가 떠 있고 제때 돌면 어떤 행도 유효기간(Google Places 좌표는 30일)을 넘겨 남지 않는다.
 *
 * <ul>
 *   <li>주기는 {@code trupass.search.provider-cache-purge-interval}(기본 1시간)이다. 서버가 뜬 뒤 {@link
 *       #INITIAL_DELAY}(1분) 지나 처음 돌고, 그 뒤로는 시작 시각 기준으로 주기마다 돈다(fixedRate).
 *   <li>지우는 기준은 {@code 지금 - (cache-ttl - 주기)}다. 주기가 {@code cache-ttl}과 같으면 지금까지 저장한 행을 모두 지운다. 그래서
 *       아직 유효한 행이 최대 한 주기 일찍 사라질 수 있다(다시 부르게 될 뿐 지난 응답을 돌려주지는 않는다).
 *   <li>주기는 가장 짧은 공급사 {@code cache-ttl} 이하여야 한다. 더 길면 한 실행 직후 저장한 행이 다음 실행까지 유효기간을 넘겨 남으므로 서버가 뜨지
 *       않는다(기본 1시간은 Ignav 6시간·SerpApi 12시간·Google Places 30일보다 짧다).
 *   <li>서버가 꺼져 있거나 뜬 뒤 {@link #INITIAL_DELAY}(1분)를 못 버티고 다시 뜨기를 되풀이하면 이 작업은 돌지 않고, 저장할 때의 정리(새로
 *       저장하는 공급사의 이미 지난 행만)만 남는다. 그동안은 유효기간이 지난 행이 남을 수 있고, 서버가 다시 떠 첫 실행이 돌 때 지워진다. 실행이 밀려 늦게 돌 때도
 *       늦은 만큼 더 남는다.
 *   <li>꺼 둔 공급사도 지운다({@link PaidProviderPolicies#all}).
 *   <li>조건으로만 지우므로 여러 인스턴스가 함께 돌아도 결과가 같다.
 *   <li>삭제가 실패해도 로그만 남기고 다음 공급사로 넘어간다. 요청 경로와 상관없다.
 * </ul>
 */
@Component
public class SearchProviderResponseCleaner {
  private static final Logger log = LoggerFactory.getLogger(SearchProviderResponseCleaner.class);

  /** 서버가 뜬 뒤 처음 돌기까지의 시간. 자주 다시 떠도 정리가 돌게 주기와 따로 짧게 둔다. */
  static final String INITIAL_DELAY = "1m";

  private final SearchProviderCallRepository repository;
  private final List<Policy> policies;
  private final Duration purgeInterval;

  @Autowired
  public SearchProviderResponseCleaner(
      SearchProviderCallRepository repository, TrupassProperties properties) {
    this(
        repository,
        PaidProviderPolicies.all(properties),
        properties.search().providerCachePurgeInterval());
  }

  /**
   * 지울 공급사와 정리 주기를 직접 준다(테스트).
   *
   * @throws IllegalArgumentException 정리 주기가 어느 공급사의 {@code cache-ttl}보다 길 때
   */
  public SearchProviderResponseCleaner(
      SearchProviderCallRepository repository, List<Policy> policies, Duration purgeInterval) {
    for (Policy policy : policies) {
      if (purgeInterval.compareTo(policy.cacheTtl()) > 0) {
        throw new IllegalArgumentException(
            "trupass.search.provider-cache-purge-interval ("
                + purgeInterval
                + ") must not exceed "
                + policy.provider()
                + " cache-ttl ("
                + policy.cacheTtl()
                + ")");
      }
    }
    this.repository = repository;
    this.policies = List.copyOf(policies);
    this.purgeInterval = purgeInterval;
  }

  @Scheduled(
      initialDelayString = INITIAL_DELAY,
      fixedRateString = "${trupass.search.provider-cache-purge-interval:1h}")
  public void purgeExpired() {
    for (Policy policy : policies) {
      try {
        int deleted = repository.deleteExpiring(policy, purgeInterval);
        if (deleted > 0) {
          log.info("{} expired cached responses deleted: {}", policy.provider(), deleted);
        }
      } catch (RuntimeException e) {
        log.warn(
            "{} expired cached responses not deleted ({})",
            policy.provider(),
            e.getClass().getSimpleName());
      }
    }
  }
}
