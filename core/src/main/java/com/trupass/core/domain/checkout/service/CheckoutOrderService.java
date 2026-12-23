package com.trupass.core.domain.checkout.service;

import com.trupass.core.domain.checkout.entity.Checkout;
import com.trupass.core.domain.checkout.repository.CheckoutRepository;
import java.util.Collection;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 결제 대사(reconciliation)가 쓰는 주문 찾기. 주문번호는 결제사에 보낸 번호({@code public_id})다. */
@Service
public class CheckoutOrderService {

  public record Order(Long checkoutId, String orderNo) {
    private static Order of(Checkout checkout) {
      return new Order(checkout.getId(), checkout.getPublicId());
    }
  }

  private final CheckoutRepository checkoutRepository;

  public CheckoutOrderService(CheckoutRepository checkoutRepository) {
    this.checkoutRepository = checkoutRepository;
  }

  /** 주문번호로 찾은 그 결제사의 주문. 없는 번호는 빠진다. */
  @Transactional(readOnly = true)
  public List<Order> byOrderNos(Collection<String> orderNos, String provider) {
    return checkoutRepository.findByPublicIdInAndPaymentProvider(orderNos, provider).stream()
        .map(Order::of)
        .toList();
  }

  /** 그중 그 결제사로 결제한 주문. */
  @Transactional(readOnly = true)
  public List<Order> byIds(Collection<Long> checkoutIds, String provider) {
    return checkoutRepository.findByIdInAndPaymentProvider(checkoutIds, provider).stream()
        .map(Order::of)
        .toList();
  }
}
