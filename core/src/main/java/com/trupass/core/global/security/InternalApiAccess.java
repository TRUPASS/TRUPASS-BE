package com.trupass.core.global.security;

import com.trupass.core.global.config.TrupassProperties;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.function.Supplier;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;
import org.springframework.stereotype.Component;

/**
 * agent 전용 경로({@code /internal/**})를 부를 수 있는지 본다. core가 agent를 부를 때 보내는 것과 같은 키를 {@code
 * X-Internal-API-Key} 헤더로 요구한다. 서버에 키가 없으면 모두 거절한다.
 *
 * <p>운영에서는 Caddy가 이 경로를 밖에 열지 않는다. 다만 Caddy와 Tomcat이 주소를 다르게 읽는 요청은 그 규칙을 비켜 올 수 있어 core도 따로 확인한다.
 */
@Component
class InternalApiAccess implements AuthorizationManager<RequestAuthorizationContext> {
  static final String KEY_HEADER = "X-Internal-API-Key";

  private final boolean keyRequired;
  private final byte[] key;

  InternalApiAccess(TrupassProperties properties) {
    this.keyRequired = properties.services().internalApiKeyRequired();
    this.key = properties.services().agentInternalApiKey().strip().getBytes(StandardCharsets.UTF_8);
  }

  @Override
  public AuthorizationDecision authorize(
      Supplier<? extends Authentication> authentication, RequestAuthorizationContext context) {
    return new AuthorizationDecision(
        !keyRequired || matches(context.getRequest().getHeader(KEY_HEADER)));
  }

  private boolean matches(String given) {
    return key.length > 0
        && given != null
        && MessageDigest.isEqual(key, given.getBytes(StandardCharsets.UTF_8));
  }
}
