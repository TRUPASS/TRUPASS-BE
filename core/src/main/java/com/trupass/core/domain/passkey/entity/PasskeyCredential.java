package com.trupass.core.domain.passkey.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * 패스키(WebAuthn 자격 증명). 민감 동작의 본인 재확인에 쓴다. 한 사용자가 여러 개 가질 수 있다.
 *
 * <p>이진 값(credential id · 공개키 데이터 · user handle)은 패딩 없는 base64url 문자열로 둔다. 개인키는 사용자의 인증기에만 있고 서버에는
 * 공개키만 있다. id는 등록 순서라서 "먼저 등록한 패스키"를 id 대소로 가린다.
 */
@Entity
@Table(name = "passkey_credentials")
public class PasskeyCredential {
  /** WebAuthn이 정한 transport 값. 이 밖의 값은 저장하지 않는다. */
  private static final Set<String> KNOWN_TRANSPORTS =
      Set.of("usb", "nfc", "ble", "smart-card", "hybrid", "internal");

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "user_id", nullable = false)
  private Long userId;

  /** credential id. 요청에 적힌 문자열이 아니라 라이브러리가 해석한 바이트를 다시 인코딩한 값이다. */
  @Column(name = "credential_id", nullable = false, length = 1400)
  private String credentialId;

  /** WebAuthn user.id(난수 32바이트). 같은 사용자의 모든 패스키가 같은 값을 갖는다. */
  @Column(name = "user_handle", nullable = false, length = 100)
  private String userHandle;

  /** aaguid + credential id + COSE 공개키. 인증 응답의 서명을 이 값으로 확인한다. */
  @Column(name = "attested_credential_data", nullable = false, length = 4000)
  private String attestedCredentialData;

  @Column(name = "sign_count", nullable = false)
  private long signCount;

  @Column(name = "uv_initialized", nullable = false)
  private boolean uvInitialized;

  @Column(name = "backup_eligible", nullable = false)
  private boolean backupEligible;

  @Column(name = "backed_up", nullable = false)
  private boolean backedUp;

  /** 쉼표로 이은 transport 목록({@code internal,hybrid}). 없으면 빈 문자열이다. */
  @Column(nullable = false, length = 100)
  private String transports;

  /** 등록한 기기 이름. FE가 보낸 표시용 값이라 본인 확인에 쓰지 않는다. 모르면 null. */
  @Column(name = "device_name", length = 100)
  private @Nullable String deviceName;

  /** 등록 시각. 삭제 승인 제약이 이 값을 보므로 DB 기본값이 아니라 Clock의 시각으로 채운다. */
  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  @Column(name = "last_used_at")
  private Instant lastUsedAt;

  protected PasskeyCredential() {}

  public PasskeyCredential(
      Long userId,
      String credentialId,
      String userHandle,
      String attestedCredentialData,
      long signCount,
      boolean uvInitialized,
      boolean backupEligible,
      boolean backedUp,
      List<String> transports,
      @Nullable String deviceName,
      Instant now) {
    this.userId = userId;
    this.credentialId = credentialId;
    this.userHandle = userHandle;
    this.attestedCredentialData = attestedCredentialData;
    this.signCount = signCount;
    this.uvInitialized = uvInitialized;
    this.backupEligible = backupEligible;
    this.backedUp = backedUp;
    this.transports = joinKnown(transports);
    this.deviceName = deviceName;
    this.createdAt = now;
  }

  private static String joinKnown(List<String> transports) {
    if (transports == null) {
      return "";
    }
    return String.join(
        ",", transports.stream().filter(KNOWN_TRANSPORTS::contains).distinct().toList());
  }

  public Long getId() {
    return id;
  }

  public Long getUserId() {
    return userId;
  }

  public String getCredentialId() {
    return credentialId;
  }

  public String getUserHandle() {
    return userHandle;
  }

  public String getAttestedCredentialData() {
    return attestedCredentialData;
  }

  public long getSignCount() {
    return signCount;
  }

  public boolean isUvInitialized() {
    return uvInitialized;
  }

  public boolean isBackupEligible() {
    return backupEligible;
  }

  public boolean isBackedUp() {
    return backedUp;
  }

  /** transport 목록. 없으면 빈 목록이다. */
  public List<String> getTransports() {
    return transports == null || transports.isEmpty()
        ? List.of()
        : Arrays.asList(transports.split(","));
  }

  public @Nullable String getDeviceName() {
    return deviceName;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }

  public Instant getLastUsedAt() {
    return lastUsedAt;
  }
}
