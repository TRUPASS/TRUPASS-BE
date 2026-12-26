package com.trupass.core.domain.user.service;

import com.trupass.core.domain.user.dto.UserReqDTO;
import com.trupass.core.domain.user.dto.UserResDTO;
import com.trupass.core.domain.user.entity.AgreementHistory;
import com.trupass.core.domain.user.entity.User;
import com.trupass.core.domain.user.entity.enums.TermsType;
import com.trupass.core.domain.user.event.UserWithdrawnEvent;
import com.trupass.core.domain.user.exception.UserErrorCode;
import com.trupass.core.domain.user.repository.AgreementHistoryRepository;
import com.trupass.core.domain.user.repository.UserRepository;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.time.Clock;
import java.time.Instant;
import java.time.Year;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 사용자 조회·가입·회원 정보·탈퇴. 다른 도메인(auth, trip 등)은 이 service로만 사용자를 다룬다. */
@Service
public class UserService {
  private final UserRepository userRepository;
  private final AgreementHistoryRepository agreementHistoryRepository;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  public UserService(
      UserRepository userRepository,
      AgreementHistoryRepository agreementHistoryRepository,
      ApplicationEventPublisher events,
      Clock clock) {
    this.userRepository = userRepository;
    this.agreementHistoryRepository = agreementHistoryRepository;
    this.events = events;
    this.clock = clock;
  }

  /**
   * Google 계정({@code sub})으로 찾고, 없으면 가입시킨다. 있으면 프로필을 최신으로 맞춘다. 탈퇴한 회원은 Google 계정과의 연결이 끊겨 있어 새로
   * 가입된다.
   */
  @Transactional
  public UserResDTO.GoogleLogin loginWithGoogle(UserReqDTO.GoogleProfile profile) {
    Instant now = clock.instant();
    // 잠그지 않으면 그사이 커밋된 탈퇴를 읽어 둔 값(모든 열)으로 덮어써, 지운 개인정보와 계정이 되살아난다.
    Optional<User> existing = userRepository.findByGoogleSubForUpdate(profile.sub());
    if (existing.isPresent()) {
      User user = existing.get();
      user.recordGoogleLogin(profile.email(), profile.name(), profile.pictureUrl(), now);
      return new UserResDTO.GoogleLogin(UserResDTO.Me.from(user), false);
    }
    User user =
        userRepository.save(
            User.fromGoogle(
                profile.sub(), profile.email(), profile.name(), profile.pictureUrl(), now));
    return new UserResDTO.GoogleLogin(UserResDTO.Me.from(user), true);
  }

  @Transactional(readOnly = true)
  public UserResDTO.Me getMe(Long userId) {
    return UserResDTO.Me.from(findActiveUser(userId));
  }

  /**
   * 회원 정보 입력·수정. 처음 저장하면 회원 정보 입력을 마친 것으로 기록한다. 같은 값을 다시 보내도 결과가 같다. 약관 동의가 바뀌었으면(새로 동의, 선택 약관 해제)
   * 이력에 남긴다.
   */
  @Transactional
  public UserResDTO.Me updateProfile(Long userId, UserReqDTO.Profile request) {
    if (request.birthYear() > Year.now(clock).getValue()) {
      throw new GeneralException(UserErrorCode.INVALID_BIRTH_YEAR);
    }
    // 로그인과 같은 이유로 잠근다. 동시에 온 저장끼리도 한 줄로 서서 약관 동의를 두 번 넣지 않는다.
    User user = findActiveUserForUpdate(userId);
    Instant now = clock.instant();
    List<User.AgreementChange> changes =
        user.updateProfile(
            request.nickname(),
            request.birthYear(),
            request.gender(),
            request.interests(),
            request.agreements().agreedTerms(),
            now);
    recordAgreementChanges(userId, changes, now);
    return UserResDTO.Me.from(user);
  }

  /**
   * 회원 탈퇴. 개인정보를 지우고 약관 동의를 모두 거둔 것으로 이력에 남긴 뒤 {@link UserWithdrawnEvent}를 발행한다(같은 트랜잭션에서 auth가
   * refresh token과 access token을 모두 폐기한다). 남은 access token은 인증 단계에서 {@code COMMON401_1}로 막히고, Redis
   * 장애로 그 기록이 없더라도 탈퇴한 회원으로 오는 요청은 {@code USER401_1}로 거절한다.
   */
  @Transactional
  public void withdraw(Long userId) {
    // 회원 행을 먼저 잠근다. 같은 행을 잠그는 개인정보 쓰기({@link #lockActiveUser})와 겹치면 한쪽이 끝날 때까지 기다린다.
    User user = findActiveUserForUpdate(userId);
    Instant now = clock.instant();
    List<User.AgreementChange> changes = user.withdraw(now);
    recordAgreementChanges(userId, changes, now);
    events.publishEvent(new UserWithdrawnEvent(userId));
  }

  /** 약관마다 지금 판. 회원 정보 입력 · 재동의 화면과 푸터에 쓴다. */
  public List<UserResDTO.TermsInfo> currentTerms() {
    return Arrays.stream(TermsType.values()).map(UserResDTO.TermsInfo::from).toList();
  }

  /**
   * 탈퇴하지 않은 회원인지 확인하면서 회원 행을 잠근다. 부르는 쪽 트랜잭션이 끝날 때까지 탈퇴({@link #withdraw})가 기다린다.
   *
   * <p>회원 개인정보를 새로 쌓는 쓰기(여행자 등록 · 수정)가 부른다. 잠그지 않고 확인하면, 확인을 통과한 뒤 탈퇴가 그 데이터를 지우고 커밋한 다음 쓰기가 저장돼
   * 탈퇴한 회원의 개인정보가 남는다. 잠그면 쓰기가 먼저일 때 탈퇴가 그 데이터까지 지우고, 탈퇴가 먼저일 때 쓰기가 {@code USER401_1}로 거절된다. 부르는 쪽
   * 트랜잭션 안에서만 쓸 수 있다.
   *
   * @throws GeneralException 없으면 {@code USER404_1}, 탈퇴했으면 {@code USER401_1}
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public void lockActiveUser(Long userId) {
    findActiveUserForUpdate(userId);
  }

  /**
   * 회원 행을 잠근다. 탈퇴했는지는 보지 않는다. 같은 회원의 refresh token을 바꾸는 일(재발급 · 재사용 감지 · 로그아웃)을 탈퇴와 함께 한 줄로 세울 때
   * 쓴다. 부르는 쪽 트랜잭션 안에서만 쓸 수 있다.
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public void lockUser(Long userId) {
    userRepository.findByIdForUpdate(userId);
  }

  /**
   * 추천(trip → AI agent)에 쓰는 회원 성향. 출생 연도 대신 연령대(10살 단위, 연 나이 기준)만 넘긴다. 회원 정보 입력 전이면 연령대는 null, 관심사는
   * 빈 목록이다.
   */
  @Transactional(readOnly = true)
  public UserResDTO.TravelPreference getTravelPreference(Long userId) {
    User user = findActiveUser(userId);
    Integer ageGroup =
        user.getBirthYear() == null
            ? null
            : ageGroup(Year.now(clock).getValue() - user.getBirthYear());
    return new UserResDTO.TravelPreference(
        ageGroup, user.getInterests().stream().sorted().toList());
  }

  /** 메일을 보낼 가입 이메일(Google 계정의 주소). 없는 회원이거나 탈퇴했으면 비어 있다. */
  @Transactional(readOnly = true)
  public Optional<String> findMailAddress(Long userId) {
    return userRepository.findById(userId).filter(u -> !u.isWithdrawn()).map(User::getEmail);
  }

  /** 탈퇴한 회원 번호를 {@code afterId} 다음부터 번호 순으로 많아야 {@code limit}개. 탈퇴할 때 지우지 못한 것을 뒤에서 지우는 작업이 쓴다. */
  @Transactional(readOnly = true)
  public List<Long> withdrawnUserIds(long afterId, int limit) {
    return userRepository.findWithdrawnIds(afterId, Limit.of(limit));
  }

  /** 나이를 10살 단위로 내린다. 34 → 30, 9 → 0 */
  static int ageGroup(int age) {
    return Math.max(0, age) / 10 * 10;
  }

  private void recordAgreementChanges(
      Long userId, List<User.AgreementChange> changes, Instant now) {
    agreementHistoryRepository.saveAll(
        changes.stream()
            .map(c -> new AgreementHistory(userId, c.type(), c.agreed(), c.version(), now))
            .toList());
  }

  /** {@link #findActiveUser}와 같고, 회원 행을 잠근다. 트랜잭션 안에서만 쓸 수 있다. */
  private User findActiveUserForUpdate(Long userId) {
    User user =
        userRepository
            .findByIdForUpdate(userId)
            .orElseThrow(() -> new GeneralException(UserErrorCode.USER_NOT_FOUND));
    if (user.isWithdrawn()) {
      throw new GeneralException(UserErrorCode.WITHDRAWN_USER);
    }
    return user;
  }

  /** 탈퇴하지 않은 회원. 없으면 USER404_1, 탈퇴했으면 USER401_1(FE는 401을 받으면 로그인을 다시 확인한다). */
  private User findActiveUser(Long userId) {
    User user =
        userRepository
            .findById(userId)
            .orElseThrow(() -> new GeneralException(UserErrorCode.USER_NOT_FOUND));
    if (user.isWithdrawn()) {
      throw new GeneralException(UserErrorCode.WITHDRAWN_USER);
    }
    return user;
  }
}
