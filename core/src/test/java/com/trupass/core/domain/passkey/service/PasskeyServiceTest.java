package com.trupass.core.domain.passkey.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

import com.trupass.core.domain.document.service.AccountMailService;
import com.trupass.core.domain.passkey.client.WebAuthnVerifier;
import com.trupass.core.domain.passkey.dto.PasskeyResDTO;
import com.trupass.core.domain.passkey.entity.PasskeyCredential;
import com.trupass.core.domain.passkey.exception.PasskeyErrorCode;
import com.trupass.core.domain.passkey.repository.PasskeyCredentialRepository;
import com.trupass.core.domain.user.service.UserService;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.config.PasskeyRelyingParty;
import com.trupass.core.global.config.TrupassProperties;
import com.trupass.core.support.MutableClock;
import com.trupass.core.support.PasskeyTestAuthenticator;
import com.trupass.core.support.PasskeyTestProperties;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class PasskeyServiceTest {
  private static final Instant NOW = Instant.parse("2026-12-08T00:00:00Z");

  private final PasskeyCredentialRepository repository = mock(PasskeyCredentialRepository.class);

  @Test
  void 부르는_쪽이_준_challenge와_내_패스키로_서명_옵션을_만든다() {
    given(repository.findAllByUserIdOrderByIdAsc(7L))
        .willReturn(
            List.of(passkey(1L, "cred-1", List.of("internal")), passkey(2L, "cred-2", List.of())));
    byte[] challenge = "결제 권한 원문의 해시라고 치자".getBytes(StandardCharsets.UTF_8);

    var options = service(PasskeyTestProperties.passkey()).authenticationOptions(7L, challenge);

    assertThat(options.challenge()).isEqualTo(Base64Url.encode(challenge));
    assertThat(Base64Url.decode(options.challenge())).isEqualTo(challenge);
    assertThat(options.rpId()).isEqualTo(PasskeyTestAuthenticator.RP_ID);
    assertThat(options.timeout()).isEqualTo(60_000);
    assertThat(options.userVerification()).isEqualTo("required");
    assertThat(options.allowCredentials())
        .containsExactly(
            new PasskeyResDTO.CredentialDescriptor("public-key", "cred-1", List.of("internal")),
            new PasskeyResDTO.CredentialDescriptor("public-key", "cred-2", List.of()));
  }

  @Test
  void 패스키가_없으면_먼저_등록하라고_거절한다() {
    given(repository.findAllByUserIdOrderByIdAsc(7L)).willReturn(List.of());

    assertThatThrownBy(
            () -> service(PasskeyTestProperties.passkey()).authenticationOptions(7L, new byte[32]))
        .isInstanceOf(GeneralException.class)
        .extracting(e -> ((GeneralException) e).getErrorCode())
        .isEqualTo(PasskeyErrorCode.NO_PASSKEY);
  }

  @Test
  void 패스키_설정이_없는_서버에서는_서명_옵션을_만들지_않는다() {
    TrupassProperties.Passkey defaults = PasskeyTestProperties.passkey();
    TrupassProperties.Passkey notConfigured =
        new TrupassProperties.Passkey(
            null,
            null,
            List.of(),
            defaults.challengeTtl(),
            defaults.stepUpTokenTtl(),
            defaults.recentLoginWindow(),
            defaults.loginTokenMaxAge(),
            defaults.deleteApprovalMinAge(),
            defaults.maxPerUser(),
            defaults.reset());

    assertThatThrownBy(() -> service(notConfigured).authenticationOptions(7L, new byte[32]))
        .isInstanceOf(GeneralException.class)
        .extracting(e -> ((GeneralException) e).getErrorCode())
        .isEqualTo(PasskeyErrorCode.NOT_CONFIGURED);
  }

  private PasskeyService service(TrupassProperties.Passkey passkey) {
    return new PasskeyService(
        repository,
        mock(UserService.class),
        mock(StepUpService.class),
        mock(WebAuthnVerifier.class),
        mock(PasskeyChallengeStore.class),
        mock(RecentLoginGate.class),
        mock(PasskeyRegistrationStore.class),
        mock(OldCardRemover.class),
        mock(AccountMailService.class),
        PasskeyRelyingParty.resolve(passkey, List.of(PasskeyTestAuthenticator.ORIGIN)),
        PasskeyTestProperties.properties(passkey),
        new MutableClock(NOW));
  }

  private static PasskeyCredential passkey(Long id, String credentialId, List<String> transports) {
    PasskeyCredential passkey =
        new PasskeyCredential(
            7L, credentialId, "aGFuZGxl", "AAAA", 0, true, false, false, transports, null, NOW);
    ReflectionTestUtils.setField(passkey, "id", id);
    return passkey;
  }
}
