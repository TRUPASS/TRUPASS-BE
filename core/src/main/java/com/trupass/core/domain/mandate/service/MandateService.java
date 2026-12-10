package com.trupass.core.domain.mandate.service;

import com.trupass.core.domain.mandate.client.AuditClient;
import com.trupass.core.domain.mandate.client.dto.AuditClientReqDTO;
import com.trupass.core.domain.mandate.client.dto.AuditClientResDTO;
import org.springframework.stereotype.Service;

/** 서명 원본·영수증 보관. 결제 권한 서명 검증은 {@link MandateRegisterService}가 패스키 서비스로 한다. */
@Service
public class MandateService {
  private final AuditClient auditClient;

  public MandateService(AuditClient auditClient) {
    this.auditClient = auditClient;
  }

  public AuditClientResDTO.Stored storeMandate(AuditClientReqDTO.Mandate mandate) {
    return auditClient.appendMandate(mandate);
  }

  public AuditClientResDTO.Stored storeReceipt(AuditClientReqDTO.Receipt receipt) {
    return auditClient.appendReceipt(receipt);
  }
}
