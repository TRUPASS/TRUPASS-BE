package com.trupass.core.support;

import java.time.Instant;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/**
 * 운영의 {@code Clock} 빈({@code ClockConfig}) 대신 {@link MutableClock}을 넣는다. 테스트 클래스에
 * {@code @Import(ClockOverride.class)}를 붙이고 {@code @Autowired MutableClock}으로 받아 시각을 옮긴다.
 *
 * <p>컨텍스트를 여러 테스트 메서드가 같이 쓰므로 {@code @BeforeEach}에서 {@code clock.set(ClockOverride.T0)}로 되돌린다.
 */
@TestConfiguration(proxyBeanMethods = false)
public class ClockOverride {
  /** 테스트 시계의 처음 시각. */
  public static final Instant T0 = Instant.parse("2026-12-01T00:00:00Z");

  @Bean
  @Primary
  public MutableClock mutableClock() {
    return new MutableClock(T0);
  }
}
