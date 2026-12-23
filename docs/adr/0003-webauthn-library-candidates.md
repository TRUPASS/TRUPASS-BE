# ADR-0003: WebAuthn(패스키) 검증 라이브러리 — webauthn4j

- 상태: accepted
- 날짜: 2026-11-10 (제안), 2026-12-02 (결정)

## 맥락

사용자는 패스키로 **한 번** 서명해 AP2 Mandate를 승인한다. core는 그 서명(WebAuthn assertion)을 검증하고, 원문을 `AuditClient`로 보관해야 한다.
초기 세팅에서는 라이브러리를 정하지 않아 의존성을 추가하지 않았다.
패스키를 처음 쓰는 기능은 결제 승인이 아니라 **민감 동작 직전의 본인 재확인(step-up)** 이다(#56: 탈퇴 · 결제수단 등록 · 삭제 · 패스키 추가 · 삭제). 이 기능을 만들면서 라이브러리를 정했다.

## 후보

| 후보 | 장점 | 확인할 점 |
| --- | --- | --- |
| Spring Security 패스키 지원 (`spring-security-webauthn`) | Spring Boot와 통합. 등록·로그인 플로우와 필터가 기본 제공됨 | 로그인 용도 중심이라 "Mandate 페이로드에 대한 서명 검증"에 맞출 수 있는지. 내부적으로 webauthn4j 사용 |
| webauthn4j | 저수준 검증 API. challenge에 임의 데이터(Mandate 해시)를 넣고 검증하기 쉬움. Spring Security가 내부에서 사용 | 등록·저장소·challenge 관리는 직접 구현해야 함 |
| Yubico `java-webauthn-server` | 성숙한 레퍼런스 구현. 문서와 테스트가 충실함 | `CredentialRepository` 구현 필요. Spring과 함께 쓴 사례 확인 |

## 결정

**`com.webauthn4j:webauthn4j-core` 0.31.10.RELEASE를 쓴다.** 테스트에는 같은 버전의 `webauthn4j-test`(소프트웨어 인증기)를 쓴다.

기준별 판정:

1. **Mandate 해시를 challenge로 묶을 수 있는가 — 충족.** challenge를 서버가 임의 바이트로 준다(`new DefaultChallenge(byte[])`). `WebAuthnVerifier` 인터페이스가 challenge 바이트를 부르는 쪽에서 받으므로, 결제 승인 때 Mandate 해시에서 만든 값을 그대로 넘기면 된다.
2. **규칙(service)과 라이브러리 의존(client)을 나눌 수 있는가 — 충족.** 라이브러리 타입은 `domain/passkey/client/webauthn4j/` 구현 패키지 안에만 둔다. service는 `domain/passkey/client/WebAuthnVerifier` 인터페이스와 `client/dto`만 본다. ArchUnit 규칙 3을 그대로 통과한다. 이후 mandate service는 passkey service를 부른다.
3. **라이선스 · 유지보수 · JDK 25 / Spring Boot 4 호환 — 충족.** Apache-2.0. JDK 25 + Boot 4.1.2에서 등록 · 인증 · 서명 횟수 갱신을 확인했다. Spring Security의 WebAuthn 지원도 이 라이브러리를 쓴다.

Spring Security 내장 WebAuthn(로그인용 필터 · 세션 기반 challenge 저장)은 쓰지 않는다. 이 서비스는 stateless JWT이고, 목적이 로그인이 아니라 동작별 재확인이다.

### 쓰는 방식

- `WebAuthnManager.createNonStrictWebAuthnManager(objectConverter)`: attestation은 `none`이고 신뢰 앵커를 두지 않는다.
- `verifyRegistrationResponseJSON(String, RegistrationParameters)`, `verifyAuthenticationResponseJSON(String, AuthenticationParameters)`: 브라우저가 준 JSON(WebAuthn L3 `toJSON()` 형식, FE의 `@simplewebauthn/browser` 출력)을 문자열로 받는다.
- `topOriginPredicate`는 설정하지 않는다. cross-origin iframe에서 만든 응답은 라이브러리가 거절한다.
- 사용자 확인(UV)은 등록 · 인증 모두 필수다.
- 이 두 메서드는 JSON 파싱 예외를 감싸지 않는다. `WebAuthnException` 계열 말고도 `JacksonException` 계열, `NullPointerException`, `IllegalArgumentException`, `BufferUnderflowException`이 그대로 올라온다. `Webauthn4jVerifier`가 요청 쪽 문제를 모두 `PASSKEY400_2`로 바꾼다.

### Jackson 버전 고정

webauthn4j 0.31.10은 Jackson 3.2.1을 끌어오고 Boot 4.1.2 BOM은 3.1.7을 관리한다. 그대로 두면 Jackson이 3.2.1로 올라가므로, webauthn4j의 Jackson 전이 의존성을 빼고 BOM이 관리하는 버전을 직접 선언했다(`core/build.gradle`, `jackson-dataformat-cbor`).
**Boot BOM을 올릴 때마다 `Webauthn4jVerifierTest`로 다시 확인한다.** 깨지면 대안은 Jackson BOM 전체를 3.2.x로 올리는 것이다(영향 범위가 커서 지금은 고르지 않았다).

## 신뢰의 뿌리와 한계

- attestation이 `none`이라 등록 응답은 브라우저 밖의 소프트웨어 인증기로도 만들 수 있다. 서버는 "어떤 기기가 만든 패스키인지"를 알지 못한다.
- 그래서 **첫 패스키의 신뢰는 전적으로 "검증된 최근 Google 로그인" 관문에 달려 있다.** 한 번만 쓰인 · 발급 5분 이내의 Google ID 토큰으로 만든 세션이고, 그 세션이 시작한 지 10분 이내여야 한다. 패스키가 없는 사용자의 탈퇴도 같은 관문을 쓴다.
- 이 관문은 훔친 ID 토큰의 지연 재전송은 막지만, **페이지 안에서 도는 악성 스크립트(XSS)는 막지 못한다.** 방금 로그인한 사용자의 페이지에서 도는 스크립트는 공격자의 패스키를 첫 패스키로 등록할 수 있다.
- 두 번째 패스키부터는 기존 패스키의 재확인이 필요하다. 나중에 등록한 패스키가 먼저 등록한 패스키의 삭제를 승인하려면 등록 뒤 72시간이 지나야 한다(`trupass.passkey.delete-approval-min-age`). 몰래 추가한 패스키로 원래 패스키를 바로 지우지 못하게 하는 것이고, 추가 자체를 막지는 못한다.
- 재확인 토큰 · challenge · 로그인 검증 표식은 Redis에 있다. Redis를 읽지 못하면 민감 동작을 통과시키지 않고 닫는다(`PASSKEY503_1`).
- 패스키를 모두 잃은 사용자는 Google 재로그인과 72시간 대기로 초기화한다(`docs/architecture.md` "패스키 초기화"). 이 길의 신뢰도 Google 계정에 달려 있어, 초기화할 때 카드와 결제 권한을 함께 없앤다.

## 재판정 조건

결제 승인(Mandate 서명)을 이 패스키에 붙이기 전에 다음을 다시 판정한다.

1. 첫 등록 관문의 강도: 서버 발급 nonce, 로그인 자체의 재사용 거절, 추가 인증.
2. 패스키 등록 · 삭제 알림과 복구 절차.
3. 삭제 승인 제약(신규 패스키 72시간)으로 충분한지.
4. FE의 CSP 적용 상태.
5. attestation / AAGUID 정책이 필요한지.

## 확인하지 못한 것

- 실제 브라우저(Chrome · Safari · Android)가 만든 JSON으로의 검증은 자동 테스트에 없다. 테스트는 소프트웨어 인증기(`webauthn4j-test`)만 쓴다. 운영에 올리기 전에 실제 기기로 등록 · 재확인을 손으로 확인한다.

## 결과

- 등록 · 저장소 · challenge 관리 · 재확인 토큰은 직접 구현했다(`domain/passkey`).
- 운영에는 `TRUPASS_PASSKEY_RP_ID`, `TRUPASS_PASSKEY_ALLOWED_ORIGINS`가 필요하다. 없어도 서버는 뜨지만 패스키 API와 민감 동작이 `PASSKEY503_2`로 닫힌다.
- RP ID는 한 번 정하면 바꾸기 어렵다. 바꾸면 이미 등록된 패스키가 모두 쓸 수 없게 된다.
