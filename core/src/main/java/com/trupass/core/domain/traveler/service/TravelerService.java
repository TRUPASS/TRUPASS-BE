package com.trupass.core.domain.traveler.service;

import com.trupass.core.domain.traveler.dto.TravelerReqDTO;
import com.trupass.core.domain.traveler.dto.TravelerResDTO;
import com.trupass.core.domain.traveler.entity.Traveler;
import com.trupass.core.domain.traveler.exception.TravelerErrorCode;
import com.trupass.core.domain.traveler.repository.TravelerRepository;
import com.trupass.core.domain.user.event.UserWithdrawnEvent;
import com.trupass.core.domain.user.service.UserService;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 여행자(탑승객 · 투숙객) 등록 · 수정 · 삭제. 외부 호출이 없어 메서드마다 트랜잭션 하나로 끝난다.
 *
 * <p>날짜 검사(생년월일, 여권 만료일)는 한국 날짜 기준이다. 본인은 한 명만 둘 수 있고, 동시에 두 요청이 본인으로 저장하면 DB 유니크 인덱스({@value
 * #SELF_CONSTRAINT})가 하나를 막는다. 인원 한도({@value #MAX_TRAVELERS}명)는 저장 전에 세기만 해서, 동시에 등록하면 한두 명 넘을 수
 * 있다(남용을 막는 한도라 잠그지 않는다).
 */
@Service
public class TravelerService {
  /** 한 회원이 등록할 수 있는 여행자 수. */
  public static final int MAX_TRAVELERS = 10;

  static final String SELF_CONSTRAINT = "uk_travelers_user_self";

  private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
  private static final LocalDate MIN_BIRTH_DATE = LocalDate.of(1900, 1, 1);
  private static final String UNIQUE_VIOLATION = "23505";

  private final TravelerRepository travelerRepository;
  private final UserService userService;
  private final Clock clock;

  public TravelerService(
      TravelerRepository travelerRepository, UserService userService, Clock clock) {
    this.travelerRepository = travelerRepository;
    this.userService = userService;
    this.clock = clock;
  }

  /** 내 여행자 목록. 본인이 맨 앞이고 나머지는 등록 순이다. */
  @Transactional(readOnly = true)
  public TravelerResDTO.Travelers list(Long userId) {
    var travelers =
        travelerRepository.findAllByUserIdOrderBySelfDescIdAsc(userId).stream()
            .map(TravelerResDTO.TravelerInfo::of)
            .toList();
    return new TravelerResDTO.Travelers(MAX_TRAVELERS, travelers);
  }

  /**
   * 주문에 넣을 여행자들. 요청한 순서대로 돌려준다.
   *
   * @throws GeneralException 내 여행자가 아닌 id가 있으면 {@code TRAVELER404_1}
   */
  @Transactional(readOnly = true)
  public List<TravelerSnapshot> snapshots(Long userId, List<Long> travelerIds) {
    return travelerIds.stream()
        .map(id ->
            travelerRepository
                .findByIdAndUserId(id, userId)
                .map(TravelerSnapshot::of)
                .orElseThrow(() -> new GeneralException(TravelerErrorCode.TRAVELER_NOT_FOUND)))
        .toList();
  }

  /**
   * 여행자를 등록한다. 여권 정보가 있으면 함께 넣는다.
   *
   * @throws GeneralException 생년월일이 범위 밖이면 {@code TRAVELER400_1}, 여권이 만료됐으면 {@code TRAVELER400_2},
   *     이미 본인이 있는데 본인으로 등록하면 {@code TRAVELER409_1}, 한도를 채웠으면 {@code TRAVELER409_2}
   */
  @Transactional
  public TravelerResDTO.TravelerInfo create(Long userId, TravelerReqDTO.CreateTraveler request) {
    // 탈퇴한 회원이면 USER401_1. 회원 행을 잠가 탈퇴와 한 줄로 선다(탈퇴 뒤에 개인정보가 남지 않게).
    userService.lockActiveUser(userId);
    LocalDate today = today();
    Traveler.Profile profile = request.toProfile();
    requireValidBirthDate(profile.birthDate(), today);
    if (request.passport() != null) {
      requireUnexpired(request.passport().expiresOn(), today);
    }
    if (travelerRepository.countByUserId(userId) >= MAX_TRAVELERS) {
      throw new GeneralException(TravelerErrorCode.TOO_MANY_TRAVELERS);
    }
    if (profile.self() && travelerRepository.existsByUserIdAndSelfTrue(userId)) {
      throw new GeneralException(TravelerErrorCode.SELF_ALREADY_REGISTERED);
    }

    Instant now = clock.instant();
    Traveler traveler = new Traveler(userId, profile, now);
    if (request.passport() != null) {
      traveler.updatePassport(request.passport().toPassport(), now);
    }
    return TravelerResDTO.TravelerInfo.of(saveAndFlush(traveler));
  }

  /**
   * 기본 정보를 고친다. 여권 정보는 그대로 둔다.
   *
   * @throws GeneralException 없거나 남의 여행자면 {@code TRAVELER404_1}, 생년월일이 범위 밖이면 {@code TRAVELER400_1},
   *     다른 여행자가 이미 본인인데 본인으로 바꾸면 {@code TRAVELER409_1}
   */
  @Transactional
  public TravelerResDTO.TravelerInfo update(
      Long userId, Long travelerId, TravelerReqDTO.UpdateTraveler request) {
    userService.lockActiveUser(userId);
    Traveler traveler = find(userId, travelerId);
    Traveler.Profile profile = request.toProfile();
    requireValidBirthDate(profile.birthDate(), today());
    if (profile.self()
        && travelerRepository.existsByUserIdAndSelfTrueAndIdNot(userId, travelerId)) {
      throw new GeneralException(TravelerErrorCode.SELF_ALREADY_REGISTERED);
    }
    traveler.updateProfile(profile, clock.instant());
    return TravelerResDTO.TravelerInfo.of(saveAndFlush(traveler));
  }

  /**
   * 여권 정보를 넣거나 바꾼다.
   *
   * @throws GeneralException 없거나 남의 여행자면 {@code TRAVELER404_1}, 여권이 만료됐으면 {@code TRAVELER400_2}
   */
  @Transactional
  public TravelerResDTO.TravelerInfo updatePassport(
      Long userId, Long travelerId, TravelerReqDTO.TravelerPassport request) {
    userService.lockActiveUser(userId);
    Traveler traveler = find(userId, travelerId);
    requireUnexpired(request.expiresOn(), today());
    traveler.updatePassport(request.toPassport(), clock.instant());
    return TravelerResDTO.TravelerInfo.of(traveler);
  }

  /**
   * 여권 정보를 지운다. 이미 없어도 성공한다.
   *
   * @throws GeneralException 없거나 남의 여행자면 {@code TRAVELER404_1}
   */
  @Transactional
  public TravelerResDTO.TravelerInfo deletePassport(Long userId, Long travelerId) {
    Traveler traveler = find(userId, travelerId);
    traveler.clearPassport(clock.instant());
    return TravelerResDTO.TravelerInfo.of(traveler);
  }

  /**
   * 여행자를 지운다. 지난 주문은 예약할 때의 값을 따로 갖고 있어 영향이 없다.
   *
   * @throws GeneralException 없거나 남의 여행자면 {@code TRAVELER404_1}
   */
  public void delete(Long userId, Long travelerId) {
    if (travelerRepository.deleteByIdAndUserId(travelerId, userId) == 0) {
      throw new GeneralException(TravelerErrorCode.TRAVELER_NOT_FOUND);
    }
  }

  /** 탈퇴하면 그 회원의 여행자를 모두 지운다. 탈퇴 트랜잭션 안에서 돈다. */
  @EventListener
  @Transactional
  public void onUserWithdrawn(UserWithdrawnEvent event) {
    travelerRepository.deleteAllByUserId(event.userId());
  }

  private Traveler find(Long userId, Long travelerId) {
    return travelerRepository
        .findByIdAndUserId(travelerId, userId)
        .orElseThrow(() -> new GeneralException(TravelerErrorCode.TRAVELER_NOT_FOUND));
  }

  /** 바로 반영해 본인 유니크 인덱스 위반을 여기서 잡는다. 앞의 확인을 동시에 통과한 두 요청 중 늦은 쪽이 {@code TRAVELER409_1}을 받는다. */
  private Traveler saveAndFlush(Traveler traveler) {
    try {
      return travelerRepository.saveAndFlush(traveler);
    } catch (DataIntegrityViolationException e) {
      if (isSelfCollision(e)) {
        throw new GeneralException(TravelerErrorCode.SELF_ALREADY_REGISTERED, e);
      }
      throw e;
    }
  }

  private LocalDate today() {
    return LocalDate.ofInstant(clock.instant(), SEOUL);
  }

  private static void requireValidBirthDate(LocalDate birthDate, LocalDate today) {
    if (birthDate.isBefore(MIN_BIRTH_DATE) || birthDate.isAfter(today)) {
      throw new GeneralException(TravelerErrorCode.INVALID_BIRTH_DATE);
    }
  }

  /** 만료일 당일까지는 유효하다. */
  private static void requireUnexpired(LocalDate expiresOn, LocalDate today) {
    if (expiresOn.isBefore(today)) {
      throw new GeneralException(TravelerErrorCode.PASSPORT_EXPIRED);
    }
  }

  /**
   * 본인 유니크 인덱스({@value #SELF_CONSTRAINT}) 위반인지. Hibernate 제약 위반은 Spring에서 일반 {@code
   * DataIntegrityViolationException}으로 오므로 원인을 따라가 제약 이름으로 가린다.
   */
  static boolean isSelfCollision(Throwable error) {
    for (Throwable e = error; e != null; e = e.getCause() == e ? null : e.getCause()) {
      if (e instanceof ConstraintViolationException violation
          && mentionsSelfConstraint(violation.getConstraintName())) {
        return true;
      }
      if (e instanceof SQLException sql
          && UNIQUE_VIOLATION.equals(sql.getSQLState())
          && mentionsSelfConstraint(sql.getMessage())) {
        return true;
      }
    }
    return false;
  }

  private static boolean mentionsSelfConstraint(String text) {
    return text != null && text.toLowerCase(Locale.ROOT).contains(SELF_CONSTRAINT);
  }
}
