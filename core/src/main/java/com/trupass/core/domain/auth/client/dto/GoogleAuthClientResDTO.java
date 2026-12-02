package com.trupass.core.domain.auth.client.dto;

import java.time.Instant;
import org.jspecify.annotations.Nullable;

public final class GoogleAuthClientResDTO {
  private GoogleAuthClientResDTO() {}

  /**
   * 검증을 통과한 Google ID 토큰의 클레임.
   *
   * @param issuedAt 토큰 발급 시각({@code iat}). 모르면 null
   * @param tokenId 이 토큰을 가리키는 식별자(서명 대상의 해시). 같은 토큰이 다시 제출됐는지 가려내는 데 쓴다. 모르면 null
   */
  public record IdToken(
      String sub,
      String email,
      boolean emailVerified,
      String name,
      String picture,
      @Nullable Instant issuedAt,
      @Nullable String tokenId) {

    /** 발급 시각 · 토큰 식별자를 모르는 호출용. 이렇게 만든 값으로 한 로그인은 "검증된 최근 로그인"이 되지 않는다. */
    public IdToken(String sub, String email, boolean emailVerified, String name, String picture) {
      this(sub, email, emailVerified, name, picture, null, null);
    }
  }
}
