package com.trupass.core.domain.auth.client.google;

import com.trupass.core.domain.auth.client.GoogleAuthClient;
import com.trupass.core.domain.auth.client.dto.GoogleAuthClientResDTO;
import com.trupass.core.domain.auth.exception.AuthErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.web.client.RestTemplate;

/**
 * Google 공개키(JWKS)로 ID 토큰을 직접 검증한다. 공개키는 Nimbus가 캐시하므로 로그인마다 Google을 부르지는 않는다.
 *
 * @see <a
 *     href="https://developers.google.com/identity/gsi/web/guides/verify-google-id-token">Verify
 *     the Google ID token</a>
 */
public class GoogleIdTokenClient implements GoogleAuthClient {
  static final String JWK_SET_URI = "https://www.googleapis.com/oauth2/v3/certs";
  static final Set<String> ISSUERS = Set.of("accounts.google.com", "https://accounts.google.com");

  /** 서명된 토큰의 형식: base64url 세 구간을 점으로 이은 것. 공백·제어 문자·패딩이 섞인 문자열은 검증기에 넘기지 않는다. */
  static final Pattern COMPACT_JWS =
      Pattern.compile("[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+");

  private final List<String> clientIds;
  private final JwtDecoder decoder;

  public GoogleIdTokenClient(
      List<String> clientIds, Duration connectTimeout, Duration readTimeout) {
    this(clientIds, jwkSetDecoder(connectTimeout, readTimeout));
  }

  /** 테스트에서 공개키를 바꿔 끼울 수 있게 decoder를 받는다. 검증 규칙은 여기서 붙인다. */
  GoogleIdTokenClient(List<String> clientIds, NimbusJwtDecoder decoder) {
    this.clientIds = clientIds.stream().map(String::strip).filter(id -> !id.isEmpty()).toList();
    decoder.setJwtValidator(
        new DelegatingOAuth2TokenValidator<>(
            new JwtTimestampValidator(),
            new JwtClaimValidator<Object>(
                JwtClaimNames.ISS, iss -> iss != null && ISSUERS.contains(iss.toString())),
            new JwtClaimValidator<List<String>>(
                JwtClaimNames.AUD,
                aud -> aud != null && aud.stream().anyMatch(this.clientIds::contains))));
    this.decoder = decoder;
  }

  private static NimbusJwtDecoder jwkSetDecoder(Duration connectTimeout, Duration readTimeout) {
    SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
    requestFactory.setConnectTimeout(connectTimeout);
    requestFactory.setReadTimeout(readTimeout);
    return NimbusJwtDecoder.withJwkSetUri(JWK_SET_URI)
        .jwsAlgorithm(SignatureAlgorithm.RS256)
        .restOperations(new RestTemplate(requestFactory))
        .build();
  }

  @Override
  public GoogleAuthClientResDTO.IdToken verifyIdToken(String idToken) {
    if (clientIds.isEmpty()) {
      throw new GeneralException(AuthErrorCode.GOOGLE_LOGIN_NOT_CONFIGURED);
    }
    // 검증 라이브러리는 앞뒤 공백류를 잘라 낸 뒤 검증한다. 여기서 걸러 두지 않으면 같은 토큰에 공백을 붙여 다른 토큰인 것처럼 다시 보낼 수 있다.
    if (idToken == null || !COMPACT_JWS.matcher(idToken).matches()) {
      throw new GeneralException(AuthErrorCode.INVALID_GOOGLE_TOKEN);
    }
    Jwt jwt;
    try {
      jwt = decoder.decode(idToken);
    } catch (BadJwtException e) {
      // 서명·형식·만료·aud·iss 검증 실패
      throw new GeneralException(AuthErrorCode.INVALID_GOOGLE_TOKEN, e);
    } catch (JwtException e) {
      // 공개키(JWKS)를 받아오지 못한 경우 등
      throw new GeneralException(AuthErrorCode.GOOGLE_UNAVAILABLE, e);
    }
    String email = jwt.getClaimAsString("email");
    if (jwt.getSubject() == null || email == null) {
      throw new GeneralException(AuthErrorCode.INVALID_GOOGLE_TOKEN);
    }
    return new GoogleAuthClientResDTO.IdToken(
        jwt.getSubject(),
        email,
        Boolean.parseBoolean(String.valueOf(jwt.getClaims().get("email_verified"))),
        jwt.getClaimAsString("name"),
        jwt.getClaimAsString("picture"),
        jwt.getIssuedAt(),
        tokenId(jwt.getTokenValue()));
  }

  /**
   * 토큰 식별자. 토큰 문자열 전체가 아니라 서명 대상({@code header.payload})의 SHA-256(hex)이다.
   *
   * <p>서명 구간의 base64url은 같은 바이트를 다른 글자로 적을 수 있다. 전체 문자열을 해시하면 마지막 글자만 바꿔 같은 토큰을 다른 토큰인 것처럼 다시 보낼 수
   * 있다. 서명 대상 구간은 한 글자만 달라도 서명이 틀리므로, 형식({@link #COMPACT_JWS})을 통과한 토큰이면 이 값이 토큰마다 하나다.
   */
  static String tokenId(String tokenValue) {
    int signatureStart = tokenValue.lastIndexOf('.');
    String signed = signatureStart < 0 ? tokenValue : tokenValue.substring(0, signatureStart);
    try {
      byte[] digest =
          MessageDigest.getInstance("SHA-256").digest(signed.getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(digest);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
