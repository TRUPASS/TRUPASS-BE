package com.trupass.core.domain.user.entity.enums;

import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/**
 * 회원 정보 입력에서 받는 약관 동의. 필수 약관에 모두 동의해야 회원 정보 입력을 마칠 수 있다.
 *
 * <p>{@link #currentVersion()}은 지금 화면에 보이는 약관의 판이다. 약관 내용을 바꾸면 FE 약관 화면과 함께 판을 올린다(예: v1 → v2). 이전
 * 판에 동의한 회원은 {@code GET /users/me}의 {@code agreements.outdated}에 그 약관이 실리고, 필수 약관이면 {@code
 * reconsentRequired}가 true가 되어 다시 동의를 받는다.
 */
public enum TermsType {
  /** (필수) Trupass 이용약관 */
  TERMS_OF_SERVICE("Trupass 이용약관", true, "v1", null),
  /** (필수) 개인정보 수집 · 이용 */
  PRIVACY_COLLECTION("개인정보 수집 · 이용", true, "v1", null),
  /** (선택) 여행 혜택 · 알림 수신(마케팅 정보 수신) */
  MARKETING("여행 혜택 · 알림 수신", false, "v1", null);

  private final String title;
  private final boolean required;
  private final String currentVersion;
  private final @Nullable String contentUrl;

  TermsType(String title, boolean required, String currentVersion, @Nullable String contentUrl) {
    this.title = title;
    this.required = required;
    this.currentVersion = currentVersion;
    this.contentUrl = contentUrl;
  }

  /** 화면에 보여 줄 약관 이름. */
  public String title() {
    return title;
  }

  public boolean isRequired() {
    return required;
  }

  /** 지금 약관의 판. user_agreements.version과 비교한다(20자 이하). */
  public String currentVersion() {
    return currentVersion;
  }

  /** 약관 본문 주소. 본문 페이지가 아직 없으면 null이다. 페이지가 생기면 위 상수에 채운다. */
  public @Nullable String contentUrl() {
    return contentUrl;
  }

  public static Set<TermsType> required() {
    return Arrays.stream(values()).filter(TermsType::isRequired).collect(Collectors.toSet());
  }
}
