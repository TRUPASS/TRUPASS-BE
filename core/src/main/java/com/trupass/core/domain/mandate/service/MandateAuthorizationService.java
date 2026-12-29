package com.trupass.core.domain.mandate.service;

import com.trupass.core.domain.mandate.entity.Mandate;
import com.trupass.core.domain.mandate.entity.enums.ApprovalMode;
import com.trupass.core.domain.mandate.entity.enums.MandateStatus;
import com.trupass.core.domain.mandate.exception.MandateErrorCode;
import com.trupass.core.domain.mandate.repository.MandateRepository;
import com.trupass.core.domain.merchant.entity.enums.OfferCategory;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.common.Money;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 결제 한 건을 결제 권한(mandate)으로 허락할 수 있는지 본다. 주문(checkout)이 주문을 만들 때와 승인할 때 부른다.
 *
 * <p>보는 것: 유효한 권한이 있는가(ACTIVE이고 오늘이 유효기간 안), 주문 항목이 권한이 허용한 항목인가, 1회 한도, 월 한도. 서명은 등록할 때 패스키로
 * 검증했고(서명 원본은 감사 저장소에 있다) 그 뒤 바뀌지 않으므로 여기서 다시 보지 않는다.
 *
 * <p>월 사용액은 부르는 쪽(주문)이 넘긴다. 결제 권한은 주문 기록을 모르고, 알아서도 안 된다(주문 → 결제 권한 방향으로만 의존한다).
 */
@Service
public class MandateAuthorizationService {
  private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

  /**
   * 허락. 주문은 이 카드로 결제하고, 승인 방식에 따라 본인 확인을 받는다.
   *
   * @param mandateId 허락한 결제 권한
   * @param paymentMethodId 결제 권한에 연결된 카드
   * @param perPaymentLimit 1회 결제 한도(원)
   */
  public record Grant(
      Long mandateId,
      Long paymentMethodId,
      ApprovalMode approvalMode,
      String cardCompany,
      String cardLast4,
      long perPaymentLimit) {

    /** 직접 결제할 때 패스키로 본인 확인을 받아야 하는가. */
    public boolean passkeyRequired() {
      return approvalMode.passkeyRequired();
    }
  }

  private final MandateRepository mandateRepository;

  public MandateAuthorizationService(MandateRepository mandateRepository) {
    this.mandateRepository = mandateRepository;
  }

  /**
   * @param amount 이번 결제 금액(사용자 결제 한 건의 합계)
   * @param categories 주문에 든 항목
   * @param usedThisMonth 이번 달(한국 시간) 이미 쓴 금액. 이 결제는 빼고 넘긴다
   * @throws GeneralException 유효한 권한이 없으면 {@code MANDATE404_2}, 허용하지 않은 항목이면 {@code MANDATE422_1},
   *     1회 한도를 넘으면 {@code MANDATE422_2}, 월 한도를 넘으면 {@code MANDATE422_3}, 원화가 아니면 {@code
   *     MANDATE422_4}
   */
  @Transactional(readOnly = true)
  public Grant authorize(
      Long userId, Money amount, Set<OfferCategory> categories, long usedThisMonth, Instant now) {
    Mandate mandate = usable(userId, now);
    requireAllowed(mandate, categories);
    if (!Money.KRW.equals(amount.currency())) {
      throw new GeneralException(MandateErrorCode.CURRENCY_NOT_SUPPORTED);
    }
    if (amount.amount() > mandate.getPerPaymentLimit()) {
      throw new GeneralException(MandateErrorCode.PER_PAYMENT_LIMIT_EXCEEDED);
    }
    if (Math.addExact(usedThisMonth, amount.amount()) > mandate.getMonthlyLimit()) {
      throw new GeneralException(MandateErrorCode.MONTHLY_LIMIT_EXCEEDED);
    }
    return grant(mandate);
  }

  /**
   * 메일로 알린 뒤 자동으로 결제하는 데 동의한 권한인지. 금액은 보지 않는다(결제할 때 {@link #authorize}가 본다).
   *
   * @throws GeneralException 유효한 권한이 없으면 {@code MANDATE404_2}, 승인 방식이 {@code AUTO_AFTER_NOTICE}가
   *     아니면 {@code MANDATE409_2}, 허용하지 않은 항목이 있으면 {@code MANDATE422_1}
   */
  @Transactional(readOnly = true)
  public Grant requireAutoAfterNotice(Long userId, Set<OfferCategory> categories, Instant now) {
    Mandate mandate = usable(userId, now);
    if (mandate.getApprovalMode() != ApprovalMode.AUTO_AFTER_NOTICE) {
      throw new GeneralException(MandateErrorCode.AUTO_PAYMENT_NOT_ALLOWED);
    }
    requireAllowed(mandate, categories);
    return grant(mandate);
  }

  /**
   * 그 결제 권한으로 직접 결제할 때 패스키 본인 확인을 받는지. 승인 방식은 서명한 뒤 바뀌지 않으므로, 권한이 폐기 · 만료됐어도 답한다. 결제를 허락하는 것은 아니다.
   *
   * @throws GeneralException 내 결제 권한이 아니면 {@code MANDATE404_2}
   */
  @Transactional(readOnly = true)
  public boolean passkeyRequired(Long userId, Long mandateId) {
    return mandateRepository
        .findByIdAndUserId(mandateId, userId)
        .map(m -> m.getApprovalMode().passkeyRequired())
        .orElseThrow(() -> new GeneralException(MandateErrorCode.NO_USABLE_MANDATE));
  }

  private Mandate usable(Long userId, Instant now) {
    LocalDate today = LocalDate.ofInstant(now, SEOUL);
    return mandateRepository
        .findByUserIdAndStatus(userId, MandateStatus.ACTIVE)
        .filter(m -> m.statusOn(today) == MandateStatus.ACTIVE)
        .orElseThrow(() -> new GeneralException(MandateErrorCode.NO_USABLE_MANDATE));
  }

  private static void requireAllowed(Mandate mandate, Set<OfferCategory> categories) {
    for (OfferCategory category : categories) {
      if (!allows(mandate, category)) {
        throw new GeneralException(MandateErrorCode.CATEGORY_NOT_ALLOWED);
      }
    }
  }

  private static Grant grant(Mandate mandate) {
    return new Grant(
        mandate.getId(),
        mandate.getPaymentMethodId(),
        mandate.getApprovalMode(),
        mandate.getCardCompany(),
        mandate.getCardLast4(),
        mandate.getPerPaymentLimit());
  }

  private static boolean allows(Mandate mandate, OfferCategory category) {
    return switch (category) {
      case FLIGHT -> mandate.isAllowFlight();
      case STAY -> mandate.isAllowStay();
      case EXPERIENCE -> mandate.isAllowExperience();
    };
  }
}
