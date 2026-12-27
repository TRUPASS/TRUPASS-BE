package com.trupass.core.domain.passkey.service;

import com.trupass.core.domain.passkey.entity.PasskeyCredential;
import com.trupass.core.domain.passkey.exception.PasskeyErrorCode;
import com.trupass.core.domain.passkey.repository.PasskeyCredentialRepository;
import com.trupass.core.domain.user.service.UserService;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.config.TrupassProperties;
import java.util.List;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 패스키 등록을 DB에 적는다. 메서드마다 회원 행을 잠그고 패스키 유무를 다시 봐서, 같은 회원의 등록이 겹쳐도 하나씩 판단한다. 결제사 · 메일 호출은 {@link
 * PasskeyService}가 트랜잭션 밖에서 한다.
 */
@Component
class PasskeyRegistrationStore {
  private final PasskeyCredentialRepository passkeyCredentialRepository;
  private final UserService userService;
  private final OldCardRemover oldCardRemover;
  private final int maxPerUser;

  PasskeyRegistrationStore(
      PasskeyCredentialRepository passkeyCredentialRepository,
      UserService userService,
      OldCardRemover oldCardRemover,
      TrupassProperties properties) {
    this.passkeyCredentialRepository = passkeyCredentialRepository;
    this.userService = userService;
    this.oldCardRemover = oldCardRemover;
    this.maxPerUser = properties.passkey().maxPerUser();
  }

  /**
   * 첫 패스키를 저장하기 전에 예전 결제 권한을 폐기하고, 지울 카드를 돌려준다.
   *
   * <p>패스키가 없는지 보는 것과 카드를 고르는 것을 한 트랜잭션에서 한다. 나누면 그사이 다른 등록이 끝나고, 그 패스키로 새로 등록한 카드까지 고를 수 있다.
   *
   * @throws GeneralException 그사이 패스키가 생겼으면 {@code PASSKEY400_1}
   */
  @Transactional
  public List<Long> closeOldMandate(Long userId) {
    requireGate(userId, PasskeyChallengeStore.Gate.RECENT_LOGIN);
    return oldCardRemover.closeMandate(userId);
  }

  /**
   * 패스키를 저장한다.
   *
   * @throws GeneralException challenge를 받은 뒤 패스키가 바뀌어 관문이 맞지 않으면 {@code PASSKEY400_1}, 한도를 채웠으면
   *     {@code PASSKEY409_2}
   */
  @Transactional
  public PasskeyCredential save(PasskeyCredential passkey, PasskeyChallengeStore.Gate gate) {
    requireGate(passkey.getUserId(), gate);
    return passkeyCredentialRepository.saveAndFlush(passkey);
  }

  private void requireGate(Long userId, PasskeyChallengeStore.Gate gate) {
    userService.lockActiveUser(userId);
    long count = passkeyCredentialRepository.countByUserId(userId);
    if (count >= maxPerUser) {
      throw new GeneralException(PasskeyErrorCode.LIMIT_EXCEEDED);
    }
    // 최근 로그인으로 받은 challenge로는 첫 패스키만, 기존 패스키로 받은 challenge로는 그 회원의 패스키가 남아 있을 때만 만든다.
    if ((gate == PasskeyChallengeStore.Gate.RECENT_LOGIN) != (count == 0)) {
      throw new GeneralException(PasskeyErrorCode.CHALLENGE_NOT_FOUND);
    }
  }
}
