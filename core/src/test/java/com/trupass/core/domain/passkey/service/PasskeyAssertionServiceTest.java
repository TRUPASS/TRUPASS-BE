package com.trupass.core.domain.passkey.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.trupass.core.domain.passkey.client.WebAuthnVerifier;
import com.trupass.core.domain.passkey.client.dto.WebAuthnClientDTO;
import com.trupass.core.domain.passkey.entity.PasskeyCredential;
import com.trupass.core.domain.passkey.exception.PasskeyErrorCode;
import com.trupass.core.domain.passkey.repository.PasskeyCredentialRepository;
import com.trupass.core.domain.passkey.repository.PasskeyResetRepository;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.support.MutableClock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class PasskeyAssertionServiceTest {
  private static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");
  private static final String JSON = "{\"id\":\"cred-1\"}";
  private static final byte[] CHALLENGE = {1, 2, 3};

  private final PasskeyCredentialRepository repository = mock(PasskeyCredentialRepository.class);
  private final WebAuthnVerifier verifier = mock(WebAuthnVerifier.class);
  private final PasskeyAssertionService service =
      new PasskeyAssertionService(
          repository, mock(PasskeyResetRepository.class), verifier, new MutableClock(NOW));

  @Test
  void 내_패스키로_한_서명이면_패스키_ID를_주고_사용_기록을_남긴다() {
    given(verifier.credentialIdOf(JSON)).willReturn("cred-1");
    given(repository.findByCredentialId("cred-1")).willReturn(Optional.of(passkey(11L, 7L)));
    given(verifier.verifyAssertion(eq(JSON), eq(CHALLENGE), any()))
        .willReturn(new WebAuthnClientDTO.AssertionResult(5, false, "aGFuZGxl"));

    PasskeyAssertionService.Verified verified = service.verify(7L, JSON, CHALLENGE);

    assertThat(verified.passkeyId()).isEqualTo(11L);
    assertThat(verified.assertionJson()).isEqualTo(JSON);
    assertThat(verified.attestedCredentialData()).isEqualTo("AAAA");
    verify(repository).recordUse(11L, 5, false, NOW);
  }

  @Test
  void 남의_패스키면_서명을_보지_않고_PASSKEY400_2() {
    given(verifier.credentialIdOf(JSON)).willReturn("cred-1");
    given(repository.findByCredentialId("cred-1")).willReturn(Optional.of(passkey(11L, 8L)));

    assertThatThrownBy(() -> service.verify(7L, JSON, CHALLENGE))
        .isInstanceOf(GeneralException.class)
        .extracting("errorCode")
        .isEqualTo(PasskeyErrorCode.VERIFICATION_FAILED);
    verify(verifier, never()).verifyAssertion(any(), any(), any());
    verify(repository, never()).recordUse(anyLong(), anyLong(), anyBoolean(), any());
  }

  @Test
  void user_handle이_다르면_PASSKEY400_2이고_사용_기록을_남기지_않는다() {
    given(verifier.credentialIdOf(JSON)).willReturn("cred-1");
    given(repository.findByCredentialId("cred-1")).willReturn(Optional.of(passkey(11L, 7L)));
    given(verifier.verifyAssertion(eq(JSON), eq(CHALLENGE), any()))
        .willReturn(new WebAuthnClientDTO.AssertionResult(5, false, "b3RoZXI"));

    assertThatThrownBy(() -> service.verify(7L, JSON, CHALLENGE))
        .isInstanceOf(GeneralException.class)
        .extracting("errorCode")
        .isEqualTo(PasskeyErrorCode.VERIFICATION_FAILED);
    verify(repository, never()).recordUse(anyLong(), anyLong(), anyBoolean(), any());
  }

  private static PasskeyCredential passkey(Long id, Long userId) {
    PasskeyCredential passkey =
        new PasskeyCredential(
            userId, "cred-1", "aGFuZGxl", "AAAA", 0, true, false, false, List.of(), null, NOW);
    ReflectionTestUtils.setField(passkey, "id", id);
    return passkey;
  }
}
