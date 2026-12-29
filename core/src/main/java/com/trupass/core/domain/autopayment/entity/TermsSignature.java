package com.trupass.core.domain.autopayment.entity;

/**
 * 자동 결제의 조건에 패스키로 서명한 기록.
 *
 * @param signedPayload 서명한 원문
 * @param assertion 검증한 서명 값(credential JSON)
 * @param auditLocation 원본을 보관한 위치
 */
public record TermsSignature(
    String signingRequestId,
    String signedPayload,
    String assertion,
    Long passkeyId,
    String auditLocation,
    String auditSha256) {}
