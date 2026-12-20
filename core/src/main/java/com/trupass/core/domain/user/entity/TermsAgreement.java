package com.trupass.core.domain.user.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import java.time.Instant;

/**
 * 약관 하나에 대한 지금 동의(user_agreements 한 줄).
 *
 * @param agreedAt 이 판에 동의한 시각.
 * @param version 동의한 약관의 판({@code TermsType#currentVersion}). 판이 올라가면 다시 동의를 받는다.
 */
@Embeddable
public record TermsAgreement(
    @Column(name = "agreed_at", nullable = false) Instant agreedAt,
    @Column(name = "version", nullable = false, length = 20) String version) {}
