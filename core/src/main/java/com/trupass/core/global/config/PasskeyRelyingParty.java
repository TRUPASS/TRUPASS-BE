package com.trupass.core.global.config;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 해석과 검증을 마친 패스키 Relying Party 설정.
 *
 * <p>설정이 틀려도 예외를 던지지 않는다. 애플리케이션은 뜨고, {@link #isConfigured()}가 false인 동안 패스키 API와 민감 동작(탈퇴 · 결제수단
 * 변경)이 {@code PASSKEY503_2}로 닫힌다. 검사에 하나라도 걸리면 전체를 미설정으로 본다(일부 origin만 받아들이지 않는다).
 */
public final class PasskeyRelyingParty {
  private static final String DEFAULT_RP_NAME = "Trupass";
  private static final Pattern HOSTNAME =
      Pattern.compile("^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)*$");

  private final String rpId;
  private final String rpName;
  private final Set<String> origins;
  private final List<String> problems;

  private PasskeyRelyingParty(
      String rpId, String rpName, Set<String> origins, List<String> problems) {
    this.rpId = rpId;
    this.rpName = rpName;
    this.origins = origins;
    this.problems = problems;
  }

  /**
   * @param passkey {@code trupass.passkey} 설정
   * @param corsOrigins CORS로 허용한 origin. 패스키 origin은 이 안에 문자열 그대로 있어야 한다
   */
  public static PasskeyRelyingParty resolve(
      TrupassProperties.Passkey passkey, List<String> corsOrigins) {
    List<String> problems = new ArrayList<>();
    String rpId = passkey.rpId() == null ? "" : passkey.rpId();
    boolean rpIdValid = HOSTNAME.matcher(rpId).matches();
    if (rpId.isEmpty()) {
      problems.add("trupass.passkey.rp-id 가 비어 있다");
    } else if (!rpIdValid) {
      problems.add("trupass.passkey.rp-id 는 소문자 호스트 이름이어야 한다(스킴 · 포트 · 경로 없이): " + rpId);
    }

    Set<String> origins = new LinkedHashSet<>();
    if (passkey.allowedOrigins() != null) {
      passkey.allowedOrigins().stream()
          .filter(origin -> origin != null && !origin.isBlank())
          .forEach(origins::add);
    }
    if (origins.isEmpty()) {
      problems.add("trupass.passkey.allowed-origins 가 비어 있다");
    }
    for (String origin : origins) {
      String host = hostOf(origin, problems);
      if (host == null) {
        continue;
      }
      if (rpIdValid && !host.equals(rpId) && !host.endsWith("." + rpId)) {
        problems.add("origin 의 호스트가 rp-id(" + rpId + ") 와 같지도 그 하위도 아니다: " + origin);
      }
      if (corsOrigins == null || !corsOrigins.contains(origin)) {
        problems.add("origin 이 CORS 허용 목록(trupass.cors)에 없다: " + origin);
      }
    }

    String rpName =
        passkey.rpName() == null || passkey.rpName().isBlank()
            ? DEFAULT_RP_NAME
            : passkey.rpName().strip();
    return new PasskeyRelyingParty(rpId, rpName, Set.copyOf(origins), List.copyOf(problems));
  }

  /** origin이 {@code scheme://host[:port]} 꼴이면 호스트를 돌려준다. 아니면 이유를 적고 null. */
  private static String hostOf(String origin, List<String> problems) {
    URI uri;
    try {
      uri = new URI(origin);
    } catch (URISyntaxException e) {
      problems.add("origin 을 해석하지 못했다: " + origin);
      return null;
    }
    String scheme = uri.getScheme();
    String host = uri.getHost();
    if (scheme == null || host == null) {
      problems.add("origin 은 scheme://host[:port] 꼴이어야 한다: " + origin);
      return null;
    }
    // 경로 · 쿼리 · 끝의 '/' · 사용자 정보가 붙었거나 대문자가 섞였으면 브라우저가 보내는 origin 과 글자가 달라진다.
    String canonical = scheme + "://" + host + (uri.getPort() >= 0 ? ":" + uri.getPort() : "");
    if (!canonical.equals(origin) || !origin.equals(origin.toLowerCase(Locale.ROOT))) {
      problems.add("origin 은 경로 · 쿼리 · 끝의 '/' 없이 소문자 scheme://host[:port] 꼴이어야 한다: " + origin);
      return null;
    }
    boolean https = scheme.equals("https");
    boolean localHttp = scheme.equals("http") && host.equals("localhost");
    if (!https && !localHttp) {
      problems.add("origin 은 https 여야 한다(http 는 localhost 만): " + origin);
      return null;
    }
    return host;
  }

  /** 설정이 모두 맞는가. false면 패스키 기능과 민감 동작을 닫는다. */
  public boolean isConfigured() {
    return problems.isEmpty();
  }

  public String rpId() {
    return rpId;
  }

  public String rpName() {
    return rpName;
  }

  /** 허용하는 origin. 설정이 틀렸을 때의 값은 쓰지 않는다. */
  public Set<String> origins() {
    return origins;
  }

  /** 설정이 틀린 이유. 맞으면 비어 있다. */
  public List<String> problems() {
    return problems;
  }
}
