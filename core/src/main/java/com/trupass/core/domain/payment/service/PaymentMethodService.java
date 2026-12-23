package com.trupass.core.domain.payment.service;

import com.trupass.core.domain.payment.client.PaymentClient;
import com.trupass.core.domain.payment.client.dto.PaymentClientReqDTO;
import com.trupass.core.domain.payment.client.dto.PaymentClientResDTO;
import com.trupass.core.domain.payment.dto.PaymentMethodReqDTO;
import com.trupass.core.domain.payment.dto.PaymentMethodResDTO;
import com.trupass.core.domain.payment.entity.PaymentCustomer;
import com.trupass.core.domain.payment.entity.PaymentMethod;
import com.trupass.core.domain.payment.entity.enums.CardType;
import com.trupass.core.domain.payment.entity.enums.PaymentMethodStatus;
import com.trupass.core.domain.payment.exception.PaymentErrorCode;
import com.trupass.core.domain.payment.repository.PaymentCustomerRepository;
import com.trupass.core.domain.payment.repository.PaymentMethodRepository;
import com.trupass.core.domain.user.service.UserService;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 결제수단(카드) 등록. PG 호출은 {@link PaymentClient}로만 한다.
 *
 * <p>PG 호출 동안 DB 트랜잭션을 잡고 있지 않도록 메서드 전체를 트랜잭션으로 묶지 않는다. 조회와 저장은 repository가 각각 트랜잭션을 연다. 예외는
 * 삭제({@link #delete})다. 결제 권한 연결과 겹치지 않게 카드 행을 잠근 채 PG를 부른다.
 */
@Service
public class PaymentMethodService {
  private static final Logger log = LoggerFactory.getLogger(PaymentMethodService.class);
  private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

  private final PaymentClient paymentClient;
  private final PaymentCustomerRepository customerRepository;
  private final PaymentMethodRepository paymentMethodRepository;
  private final UserService userService;
  private final TransactionTemplate transaction;
  private final Clock clock;

  public PaymentMethodService(
      PaymentClient paymentClient,
      PaymentCustomerRepository customerRepository,
      PaymentMethodRepository paymentMethodRepository,
      UserService userService,
      PlatformTransactionManager transactionManager,
      Clock clock) {
    this.paymentClient = paymentClient;
    this.customerRepository = customerRepository;
    this.paymentMethodRepository = paymentMethodRepository;
    this.userService = userService;
    this.transaction = new TransactionTemplate(transactionManager);
    this.clock = clock;
  }

  /**
   * 사용자의 PG 고객 키. 없으면 만든다. FE는 이 값으로 카드 등록창을 열고, 등록 요청에 다시 보낸다({@code GET /payment-methods}에서
   * 내려준다).
   *
   * <p>만들 때는 회원 행을 잠근다. 잠그지 않으면 탈퇴가 고객에 탈퇴를 적은 뒤({@link WithdrawnCardStore}) 표시가 없는 고객이 새로 생기고, 그
   * 고객의 카드는 지워지지 않는다.
   *
   * @throws GeneralException 만들어야 하는데 탈퇴한 회원이면 {@code USER401_1}
   */
  public String customerKey(Long userId) {
    return customerRepository
        .findById(userId)
        .map(PaymentCustomer::getCustomerKey)
        .orElseGet(() -> {
          PaymentCustomer created = PaymentCustomer.create(userId, clock.instant());
          transaction.executeWithoutResult(status -> {
            userService.lockActiveUser(userId);
            customerRepository.insertIfAbsent(
                userId, created.getCustomerKey(), created.getCreatedAt());
          });
          // 동시에 만든 요청이 있으면 먼저 들어간 값이 남는다. 다시 읽어 그 값을 돌려준다.
          return customerRepository
              .findById(userId)
              .map(PaymentCustomer::getCustomerKey)
              .orElseThrow();
        });
  }

  /** 내 카드 목록과 고객 키. 삭제한 카드는 빼고 최근 등록 순으로 준다. 고객 키가 아직 없으면 이때 만든다(여러 번 불러도 같은 값이다). */
  public PaymentMethodResDTO.PaymentMethods list(Long userId) {
    String customerKey = customerKey(userId);
    LocalDate today = today();
    var paymentMethods =
        paymentMethodRepository
            .findAllByUserIdAndStatusOrderByIdDesc(userId, PaymentMethodStatus.ACTIVE)
            .stream()
            .map(paymentMethod ->
                PaymentMethodResDTO.PaymentMethodInfo.of(
                    paymentMethod, paymentMethod.isLinkedToMandate(today)))
            .toList();
    return new PaymentMethodResDTO.PaymentMethods(customerKey, paymentMethods);
  }

  /** 등록돼 있는 내 카드의 ID. 패스키를 초기화할 때 모두 지우려고 읽는다. */
  public List<Long> activeCardIds(Long userId) {
    return paymentMethodRepository
        .findAllByUserIdAndStatusOrderByIdDesc(userId, PaymentMethodStatus.ACTIVE)
        .stream()
        .map(PaymentMethod::getId)
        .toList();
  }

  /**
   * 결제 권한(mandate)에 묶을 내 카드 한 건. 삭제한 카드와 남의 카드는 없는 것으로 본다. 결제 토큰은 꺼내지 않는다.
   *
   * @throws GeneralException 내 ACTIVE 결제수단이 아니면 {@code PAYMENT404_2}
   */
  public PaymentMethodResDTO.PaymentMethodInfo activeCard(Long userId, Long paymentMethodId) {
    PaymentMethod paymentMethod =
        paymentMethodRepository
            .findByIdAndUserIdAndStatus(paymentMethodId, userId, PaymentMethodStatus.ACTIVE)
            .orElseThrow(() -> new GeneralException(PaymentErrorCode.PAYMENT_METHOD_NOT_FOUND));
    return PaymentMethodResDTO.PaymentMethodInfo.of(
        paymentMethod, paymentMethod.isLinkedToMandate(today()));
  }

  /**
   * 카드 등록창이 돌려준 authKey로 결제 토큰을 발급받아 카드를 등록한다.
   *
   * <p>customerKey는 그 사용자에게 서버가 만들어 준 값이어야 한다. 다른 사람의 고객 키로 발급받은 토큰을 내 카드로 등록하는 것을 막는다.
   */
  public PaymentMethodResDTO.PaymentMethodInfo register(
      Long userId, PaymentMethodReqDTO.Register request) {
    PaymentCustomer customer =
        customerRepository
            .findById(userId)
            .filter(found -> found.getCustomerKey().equals(request.customerKey()))
            .orElseThrow(() -> new GeneralException(PaymentErrorCode.INVALID_CUSTOMER_KEY));

    PaymentClientResDTO.BillingKey issued =
        paymentClient.issueBillingKey(
            new PaymentClientReqDTO.IssueBillingKey(request.authKey(), customer.getCustomerKey()));

    PaymentMethod paymentMethod =
        new PaymentMethod(
            userId,
            issued.billingKey(),
            issued.cardCompany(),
            toCardType(issued.cardType()),
            issued.cardLast4(),
            issued.expiryMonth(),
            issued.expiryYear(),
            clock.instant());
    try {
      paymentMethodRepository.save(paymentMethod);
    } catch (RuntimeException e) {
      // 저장하지 못하면 PG에만 남는 토큰이 생긴다. 폐기해 두고 원래 예외를 던진다.
      revokeQuietly(issued.billingKey(), customer.getCustomerKey());
      throw e;
    }

    // 새로 등록한 카드는 결제 권한에 묶여 있지 않다.
    return PaymentMethodResDTO.PaymentMethodInfo.of(paymentMethod, false);
  }

  /**
   * 내 카드를 삭제한다. PG 결제 토큰을 먼저 폐기하고 DELETED로 바꾼다. PG 폐기가 실패하면 카드는 그대로 남고, 다시 시도하면 된다(PG 폐기는 여러 번 불러도
   * 결과가 같다). 반대 순서면 PG가 실패했을 때 아무도 정리하지 못하는 토큰이 남는다.
   *
   * <p>없는 결제수단, 남의 것, 이미 삭제한 것은 모두 PAYMENT404_2다. 유효한 결제 권한에 묶인 카드는 PAYMENT409_1이고 PG를 부르지 않는다.
   *
   * <p>카드 행을 잠근 트랜잭션 안에서 확인 · PG 폐기 · 저장을 한다. 결제 권한 등록의 연결({@link #linkMandate})도 같은 행을 잠그므로, 연결
   * 여부를 확인한 뒤 PG를 부르는 사이에 등록이 이 카드를 묶을 수 없다(등록은 기다렸다가 삭제된 카드로 보고 PAYMENT404_2, 반대로 등록이 먼저면 삭제가
   * PAYMENT409_1). PG 응답을 기다리는 동안 DB 연결과 이 행의 잠금을 잡지만, 한 카드에만 걸리고 PG 호출 시간 제한 안에서 끝난다. PG가 실패하거나
   * 서버가 멈추면 트랜잭션이 되돌아가 카드는 ACTIVE로 남고, 다시 삭제하면 된다.
   */
  @Transactional
  public void delete(Long userId, Long paymentMethodId) {
    PaymentMethod paymentMethod =
        paymentMethodRepository
            .findActiveForUpdate(paymentMethodId, userId)
            .orElseThrow(() -> new GeneralException(PaymentErrorCode.PAYMENT_METHOD_NOT_FOUND));
    if (paymentMethod.isLinkedToMandate(today())) {
      throw new GeneralException(PaymentErrorCode.PAYMENT_METHOD_LINKED_TO_MANDATE);
    }
    // 결제수단이 있으면 등록할 때 쓴 고객 키도 있다.
    String customerKey =
        customerRepository
            .findById(userId)
            .map(PaymentCustomer::getCustomerKey)
            .orElseThrow(() -> new IllegalStateException("결제수단에 고객 키가 없습니다: " + userId));

    paymentClient.revokeBillingKey(
        new PaymentClientReqDTO.RevokeBillingKey(paymentMethod.billingKeyForPg(), customerKey));

    paymentMethod.delete(clock.instant());
    paymentMethodRepository.save(paymentMethod);
  }

  /**
   * 결제 권한 등록에서 부른다. 내 ACTIVE 카드를 그 결제 권한에 묶는다. 부르는 쪽의 트랜잭션 안에서 카드 행을 잠그고 저장한다(삭제와 한 줄로 선다).
   *
   * @param validUntil 결제 권한의 유효기간 마지막 날(한국 날짜)
   * @throws GeneralException 내 ACTIVE 결제수단이 아니면 {@code PAYMENT404_2}
   */
  public void linkMandate(Long userId, Long paymentMethodId, Long mandateId, LocalDate validUntil) {
    PaymentMethod paymentMethod =
        paymentMethodRepository
            .findActiveForUpdate(paymentMethodId, userId)
            .orElseThrow(() -> new GeneralException(PaymentErrorCode.PAYMENT_METHOD_NOT_FOUND));
    paymentMethod.linkMandate(mandateId, validUntil, clock.instant());
    paymentMethodRepository.save(paymentMethod);
  }

  /**
   * 결제 권한을 폐기하거나 새 권한으로 바꿀 때 부른다. 카드가 그 권한에 묶여 있을 때만 연결을 푼다. 카드가 없으면 아무것도 하지 않는다.
   *
   * <p>부르는 쪽의 트랜잭션 안에서 카드 행을 잠그고 읽는다. 유효기간이 지난 권한에 묶인 카드는 지울 수 있어서, 잠그지 않으면 그사이 커밋된 삭제를 읽은
   * 상태(ACTIVE)로 되돌려 쓸 수 있다. 잠그면 삭제가 끝난 뒤의 값(DELETED)을 읽고 연결 열만 비운다.
   */
  public void unlinkMandate(Long userId, Long paymentMethodId, Long mandateId) {
    paymentMethodRepository
        .findForUpdate(paymentMethodId, userId)
        .ifPresent(paymentMethod -> {
          paymentMethod.unlinkMandate(mandateId, clock.instant());
          paymentMethodRepository.save(paymentMethod);
        });
  }

  private LocalDate today() {
    return LocalDate.ofInstant(clock.instant(), SEOUL);
  }

  private void revokeQuietly(String billingKey, String customerKey) {
    try {
      paymentClient.revokeBillingKey(
          new PaymentClientReqDTO.RevokeBillingKey(billingKey, customerKey));
    } catch (RuntimeException e) {
      log.warn("저장하지 못한 결제수단의 billing key를 폐기하지 못했습니다.", e);
    }
  }

  private static CardType toCardType(PaymentClientResDTO.CardType cardType) {
    return switch (cardType) {
      case CREDIT -> CardType.CREDIT;
      case CHECK -> CardType.CHECK;
    };
  }
}
