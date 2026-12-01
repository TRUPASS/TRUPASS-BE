package com.trupass.core.global.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** {@code @Scheduled} 주기 작업을 켠다(예: 유료 공급사 응답 캐시의 지난 행 정리). */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
public class SchedulingConfig {}
