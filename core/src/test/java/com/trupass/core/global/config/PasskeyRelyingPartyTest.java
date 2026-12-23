package com.trupass.core.global.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

class PasskeyRelyingPartyTest {
  private static final String FE = "https://www.trupass.online";

  @Test
  void RP_ID와_origin이_맞으면_설정된_것으로_본다() {
    PasskeyRelyingParty production =
        resolve("trupass.online", List.of(FE), List.of(FE, "https://admin.trupass.online"));
    assertThat(production.isConfigured()).isTrue();
    assertThat(production.problems()).isEmpty();
    assertThat(production.rpId()).isEqualTo("trupass.online");
    assertThat(production.rpName()).isEqualTo("Trupass");
    assertThat(production.origins()).containsExactly(FE);

    PasskeyRelyingParty local =
        resolve("localhost", List.of("http://localhost:5173"), List.of("http://localhost:5173"));
    assertThat(local.isConfigured()).isTrue();

    // origin의 호스트가 RP ID와 같아도 된다.
    assertThat(
            resolve(
                    "trupass.online",
                    List.of("https://trupass.online"),
                    List.of("https://trupass.online"))
                .isConfigured())
        .isTrue();
  }

  @Test
  void RP_ID가_비었거나_호스트_이름이_아니면_미설정이다() {
    assertProblem(resolve("", List.of(FE), List.of(FE)), "trupass.passkey.rp-id 가 비어 있다");
    assertProblem(resolve(null, List.of(FE), List.of(FE)), "trupass.passkey.rp-id 가 비어 있다");
    assertProblem(
        resolve("https://trupass.online", List.of(FE), List.of(FE)),
        "trupass.passkey.rp-id 는 소문자 호스트 이름이어야 한다(스킴 · 포트 · 경로 없이): https://trupass.online");
    assertThat(resolve("Trupass.Online", List.of(FE), List.of(FE)).isConfigured()).isFalse();
    assertThat(resolve("trupass.online:443", List.of(FE), List.of(FE)).isConfigured()).isFalse();
  }

  @Test
  void origin이_비었으면_미설정이다() {
    assertProblem(
        resolve("trupass.online", List.of(), List.of(FE)),
        "trupass.passkey.allowed-origins 가 비어 있다");
    assertProblem(
        resolve("trupass.online", null, List.of(FE)), "trupass.passkey.allowed-origins 가 비어 있다");
    assertProblem(
        resolve("trupass.online", List.of(" "), List.of(FE)),
        "trupass.passkey.allowed-origins 가 비어 있다");
  }

  @Test
  void http_origin은_localhost만_받는다() {
    String origin = "http://www.trupass.online";

    assertProblem(
        resolve("trupass.online", List.of(origin), List.of(origin)),
        "origin 은 https 여야 한다(http 는 localhost 만): " + origin);
  }

  @Test
  void origin의_호스트가_RP_ID_범위_밖이면_미설정이다() {
    for (String origin : List.of("https://evil.example.com", "https://eviltrupass.online")) {
      assertProblem(
          resolve("trupass.online", List.of(origin), List.of(origin)),
          "origin 의 호스트가 rp-id(trupass.online) 와 같지도 그 하위도 아니다: " + origin);
    }
    // 하위 도메인을 RP ID로 두면 상위 도메인의 origin은 범위 밖이다.
    assertThat(
            resolve(
                    "www.trupass.online",
                    List.of("https://trupass.online"),
                    List.of("https://trupass.online"))
                .isConfigured())
        .isFalse();
  }

  @Test
  void origin이_CORS_허용_목록에_없으면_미설정이다() {
    assertProblem(
        resolve("trupass.online", List.of(FE), List.of("https://admin.trupass.online")),
        "origin 이 CORS 허용 목록(trupass.cors)에 없다: " + FE);
    assertProblem(
        resolve("trupass.online", List.of(FE), null),
        "origin 이 CORS 허용 목록(trupass.cors)에 없다: " + FE);
  }

  @Test
  void 경로나_끝의_슬래시_대문자가_붙은_origin은_미설정이다() {
    for (String origin :
        List.of(FE + "/app", FE + "/", FE + "?a=1", "https://WWW.trupass.online")) {
      assertProblem(
          resolve("trupass.online", List.of(origin), List.of(origin)),
          "origin 은 경로 · 쿼리 · 끝의 '/' 없이 소문자 scheme://host[:port] 꼴이어야 한다: " + origin);
    }
    assertProblem(
        resolve("trupass.online", List.of("www.trupass.online"), List.of("www.trupass.online")),
        "origin 은 scheme://host[:port] 꼴이어야 한다: www.trupass.online");
    assertProblem(
        resolve("trupass.online", List.of("https://a b"), List.of("https://a b")),
        "origin 을 해석하지 못했다: https://a b");
  }

  @Test
  void 여러_origin_가운데_하나만_틀려도_미설정이고_이유를_모두_적는다() {
    PasskeyRelyingParty relyingParty =
        resolve("", List.of(FE, "http://evil.example.com"), List.of(FE));

    assertThat(relyingParty.isConfigured()).isFalse();
    assertThat(relyingParty.problems())
        .containsExactly(
            "trupass.passkey.rp-id 가 비어 있다",
            "origin 은 https 여야 한다(http 는 localhost 만): http://evil.example.com");
  }

  @Test
  void RP_이름이_비면_기본값을_쓴다() {
    PasskeyRelyingParty relyingParty =
        PasskeyRelyingParty.resolve(passkey("trupass.online", " ", List.of(FE)), List.of(FE));

    assertThat(relyingParty.rpName()).isEqualTo("Trupass");
    assertThat(relyingParty.isConfigured()).isTrue();
  }

  private static void assertProblem(PasskeyRelyingParty relyingParty, String problem) {
    assertThat(relyingParty.isConfigured()).isFalse();
    assertThat(relyingParty.problems()).contains(problem);
  }

  private static PasskeyRelyingParty resolve(
      String rpId, List<String> origins, List<String> corsOrigins) {
    return PasskeyRelyingParty.resolve(passkey(rpId, "Trupass", origins), corsOrigins);
  }

  private static TrupassProperties.Passkey passkey(
      String rpId, String rpName, List<String> origins) {
    return new TrupassProperties.Passkey(
        rpId,
        rpName,
        origins,
        Duration.ofMinutes(5),
        Duration.ofMinutes(5),
        Duration.ofMinutes(10),
        Duration.ofMinutes(5),
        Duration.ofHours(72),
        10,
        new TrupassProperties.PasskeyReset(Duration.ofHours(72), Duration.ofDays(7), true));
  }
}
