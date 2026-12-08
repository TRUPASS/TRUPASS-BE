package com.trupass.core.domain.mandate.service;

import com.trupass.core.domain.mandate.entity.enums.AllowedItem;
import com.trupass.core.domain.mandate.entity.enums.ApprovalMode;
import java.time.LocalDate;
import java.util.List;

/**
 * 권한 증명서 내용. 사용자가 서명하는 대상이고, 화면에 그대로 보여 준다.
 *
 * @param holderName 발급 대상 이름(Google 계정 이름, 없으면 닉네임)
 * @param allowedItems 허용 항목. 항상 {@link AllowedItem} 선언 순서다
 * @param validFrom 유효기간 시작(서명한 날, 한국 시간)
 * @param validUntil 유효기간 끝(그날 포함, 한국 시간)
 */
public record MandateDocument(
    String holderName,
    String email,
    String cardCompany,
    String cardLast4,
    long perPaymentLimit,
    long monthlyLimit,
    List<AllowedItem> allowedItems,
    LocalDate validFrom,
    LocalDate validUntil,
    ApprovalMode approvalMode) {

  public MandateDocument {
    allowedItems = allowedItems.stream().distinct().sorted().toList();
  }
}
