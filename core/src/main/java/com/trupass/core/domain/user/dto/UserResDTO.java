package com.trupass.core.domain.user.dto;

import com.trupass.core.domain.user.entity.User;
import com.trupass.core.domain.user.entity.enums.Gender;
import com.trupass.core.domain.user.entity.enums.TermsType;
import com.trupass.core.domain.user.entity.enums.TravelInterest;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;

public final class UserResDTO {
  private UserResDTO() {}

  /** 내 정보. {@code GET /users/me}와 로그인 응답의 {@code user}가 이 형식이다. */
  public record Me(
      Long userId,
      String email,
      @Schema(description = "Google 계정의 이름. 없을 수 있다") String name,
      @Schema(description = "Google 계정의 프로필 사진 주소. 없을 수 있다") String pictureUrl,
      @Schema(description = "닉네임. 회원 정보 입력 전에는 null") String nickname,
      @Schema(description = "출생 연도. 회원 정보 입력 전에는 null") Integer birthYear,
      @Schema(description = "성별. 고르지 않았으면 null") Gender gender,
      @Schema(description = "여행 관심사(0~3개)") List<TravelInterest> interests,
      @Schema(description = "약관 동의") AgreementStatus agreements,
      @Schema(description = "회원 정보 입력을 마쳤는가. false 면 회원 정보 입력(/signup)으로 보낸다")
          boolean profileCompleted,
      Instant createdAt) {

    public static Me from(User user) {
      return new Me(
          user.getId(),
          user.getEmail(),
          user.getName(),
          user.getPictureUrl(),
          user.getNickname(),
          user.getBirthYear(),
          user.getGender(),
          user.getInterests().stream().sorted().toList(),
          AgreementStatus.from(user),
          user.isProfileCompleted(),
          user.getCreatedAt());
    }
  }

  /** 약관 동의 여부. 요청({@code UserReqDTO.Agreements})과 같은 모양에 마케팅 수신 동의 시각과 약관 판 확인을 더했다. */
  public record AgreementStatus(
      boolean termsOfService,
      boolean privacyCollection,
      boolean marketing,
      @Schema(description = "지금 유지 중인 마케팅(여행 혜택 · 알림) 수신 동의를 한 시각. 동의하지 않았으면 null")
          Instant marketingAgreedAt,
      @Schema(description = "동의는 했지만 지금 판이 아닌 판에 동의한 약관. 없으면 빈 배열") List<TermsType> outdated,
      @Schema(
              description =
                  "필수 약관 중 지금 판에 동의하지 않은 것이 있으면 true. FE는 재동의 화면을 띄우고 PUT /users/me/profile 로"
                      + " 다시 동의를 받는다. 회원 정보 입력 전이면 false")
          boolean reconsentRequired) {

    static AgreementStatus from(User user) {
      return new AgreementStatus(
          user.hasAgreed(TermsType.TERMS_OF_SERVICE),
          user.hasAgreed(TermsType.PRIVACY_COLLECTION),
          user.hasAgreed(TermsType.MARKETING),
          user.agreedAt(TermsType.MARKETING),
          user.outdatedAgreements(),
          user.isReconsentRequired());
    }
  }

  /**
   * 약관 하나의 지금 판. {@code GET /terms}.
   *
   * @param title 화면에 보여 줄 약관 이름
   * @param version 지금 약관의 판(예: v1). 바뀌면 이전 판에 동의한 회원은 다시 동의해야 한다.
   * @param contentUrl 약관 본문 주소. 본문 페이지가 없으면 null
   */
  public record TermsInfo(
      TermsType type,
      @Schema(description = "화면에 보여 줄 약관 이름", example = "Trupass 이용약관") String title,
      @Schema(description = "필수 동의 여부") boolean required,
      @Schema(description = "지금 약관의 판. 바뀌면 이전 판에 동의한 회원은 다시 동의해야 한다", example = "v1")
          String version,
      @Schema(description = "약관 본문 주소([보기]). 본문 페이지가 없으면 null", nullable = true)
          @Nullable String contentUrl) {

    public static TermsInfo from(TermsType type) {
      return new TermsInfo(
          type, type.title(), type.isRequired(), type.currentVersion(), type.contentUrl());
    }
  }

  /**
   * 추천에 쓰는 회원 성향(서비스 내부용, API 응답 아님). 출생 연도 대신 연령대만 담는다.
   *
   * @param ageGroup 10살 단위 연령대(예: 30). 회원 정보 입력 전이면 null
   * @param interests 여행 관심사. 회원 정보 입력 전이면 빈 목록
   */
  public record TravelPreference(Integer ageGroup, List<TravelInterest> interests) {}

  /** Google 로그인 결과. {@code newUser}가 true면 이번에 가입했다. */
  public record GoogleLogin(Me user, boolean newUser) {}
}
