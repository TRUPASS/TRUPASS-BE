package com.trupass.core.domain.passkey.service;

import com.trupass.core.domain.mandate.service.MandateRevokeService;
import com.trupass.core.domain.payment.exception.PaymentErrorCode;
import com.trupass.core.domain.payment.service.PaymentMethodService;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * 예전 패스키로 지키던 카드와 결제 권한을 없앤다. 패스키를 초기화할 때와, 패스키가 하나도 없는 회원이 첫 패스키를 등록할 때 쓴다.
 *
 * <p>패스키가 없으면 방금 한 Google 로그인만으로 새 패스키를 만들 수 있다. 예전 카드가 남아 있으면 Google 계정을 빼앗은 사람이 그 패스키로 결제 권한을 새로
 * 서명해 그 카드로 결제할 수 있다.
 */
@Component
class OldCardRemover {
  private final MandateRevokeService mandateRevokeService;
  private final PaymentMethodService paymentMethodService;

  OldCardRemover(
      MandateRevokeService mandateRevokeService, PaymentMethodService paymentMethodService) {
    this.mandateRevokeService = mandateRevokeService;
    this.paymentMethodService = paymentMethodService;
  }

  /**
   * 결제 권한을 폐기하고 카드를 결제사에서도 지운다. 없으면 아무것도 하지 않는다. 도중에 실패해도 다시 부르면 이어서 지운다.
   *
   * @throws GeneralException 결제사가 카드를 지우지 못하면 {@code PAYMENT502_1} · {@code PAYMENT504_1}
   */
  void remove(Long userId) {
    removeCards(userId, closeMandate(userId));
  }

  /** 결제 권한을 폐기하고, 지울 카드의 ID를 돌려준다. DB만 바꾼다. */
  List<Long> closeMandate(Long userId) {
    mandateRevokeService.revokeActive(userId);
    return paymentMethodService.activeCardIds(userId);
  }

  /**
   * 고른 카드를 결제사에서도 지운다.
   *
   * @return 지운 카드 수. 그사이 다른 요청이 지운 카드는 세지 않는다
   * @throws GeneralException 결제사가 카드를 지우지 못하면 {@code PAYMENT502_1} · {@code PAYMENT504_1}
   */
  int removeCards(Long userId, List<Long> paymentMethodIds) {
    int removed = 0;
    for (Long paymentMethodId : paymentMethodIds) {
      try {
        paymentMethodService.delete(userId, paymentMethodId);
        removed++;
      } catch (GeneralException e) {
        // 그사이 이미 지운 카드다.
        if (e.getErrorCode() != PaymentErrorCode.PAYMENT_METHOD_NOT_FOUND) {
          throw e;
        }
      }
    }
    return removed;
  }
}
