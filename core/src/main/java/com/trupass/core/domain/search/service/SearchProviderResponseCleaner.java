package com.trupass.core.domain.search.service;

import com.trupass.core.domain.search.repository.SearchProviderCallRepository;
import com.trupass.core.domain.search.repository.SearchProviderCallRepository.Policy;
import com.trupass.core.global.config.PaidProviderPolicies;
import com.trupass.core.global.config.TrupassProperties;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 유료 공급사 응답 캐시({@code search_provider_responses})에서 유효기간({@code cache-ttl})이 지난 행을 주기적으로 지운다. 새 호출이
 * 없어 저장 때 정리가 돌지 않아도 Google Places 좌표가 30일 넘게 남지 않게 한다.
 *
 * <ul>
 *   <li>주기는 {@code trupass.search.provider-cache-purge-interval}(기본 1시간)이고, 서버가 뜬 뒤 한 주기가 지나 처음 돈다.
 *   <li>꺼 둔 공급사도 지운다({@link PaidProviderPolicies#all}).
 *   <li>조건으로만 지우므로 여러 인스턴스가 함께 돌아도 결과가 같다.
 *   <li>삭제가 실패해도 로그만 남기고 다음 공급사로 넘어간다. 요청 경로와 상관없다.
 * </ul>
 */
@Component
public class SearchProviderResponseCleaner {
  private static final Logger log = LoggerFactory.getLogger(SearchProviderResponseCleaner.class);

  private final SearchProviderCallRepository repository;
  private final List<Policy> policies;

  @Autowired
  public SearchProviderResponseCleaner(
      SearchProviderCallRepository repository, TrupassProperties properties) {
    this(repository, PaidProviderPolicies.all(properties));
  }

  /** 지울 공급사를 직접 준다(테스트). */
  public SearchProviderResponseCleaner(
      SearchProviderCallRepository repository, List<Policy> policies) {
    this.repository = repository;
    this.policies = List.copyOf(policies);
  }

  @Scheduled(
      initialDelayString = "${trupass.search.provider-cache-purge-interval:1h}",
      fixedDelayString = "${trupass.search.provider-cache-purge-interval:1h}")
  public void purgeExpired() {
    for (Policy policy : policies) {
      try {
        int deleted = repository.deleteExpired(policy);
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
