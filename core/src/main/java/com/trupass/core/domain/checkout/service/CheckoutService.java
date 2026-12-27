package com.trupass.core.domain.checkout.service;

import com.trupass.core.domain.checkout.dto.CheckoutResDTO;
import com.trupass.core.domain.checkout.entity.Checkout;
import com.trupass.core.domain.checkout.entity.CheckoutStep;
import com.trupass.core.domain.checkout.entity.enums.CheckoutStatus;
import com.trupass.core.domain.checkout.event.DirectCheckoutEvent;
import com.trupass.core.domain.checkout.exception.CheckoutErrorCode;
import com.trupass.core.domain.mandate.service.MandateAuthorizationService;
import com.trupass.core.domain.merchant.entity.enums.OfferCategory;
import com.trupass.core.domain.passkey.entity.enums.StepUpAction;
import com.trupass.core.domain.passkey.service.StepUpService;
import com.trupass.core.domain.payment.service.PaymentChargeService;
import com.trupass.core.domain.user.event.UserWithdrawnEvent;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.common.Money;
import java.time.Clock;
import java.time.Instant;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 주문을 만들고 진행을 뒤에서 시작한다. 진행은 {@link CheckoutRunner}가 하고, 서버가 중간에 꺼지면 {@link CheckoutResumer}가 이어 간다.
 *
 * <p>이 클래스는 트랜잭션을 열지 않는다. 주문 저장은 {@link CheckoutStore}의 짧은 트랜잭션이고, 진행(외부 호출)은 저장이 커밋된 뒤 다른 스레드에서
 * 한다.
 */
@Service
public class CheckoutService {
  private static final Logger log = LoggerFactory.getLogger(CheckoutService.class);
  static final int MAX_ITEMS = 5;
  private static final String RUNNING_CONSTRAINT = "uk_checkouts_user_running";

  /**
   * 주문 항목 하나(판매자마다 하나).
   *
   * @param amount 이 항목의 금액(통화 최소 단위). 서버가 확정한 금액만 넘긴다.
   */
  public record StartItem(
      String merchantId,
      String offerId,
      OfferCategory category,
      String title,
      int quantity,
      long amount) {}

  /** 주문 만들기. 결제 권한 검증과 조합 → 항목 변환은 2단계에서 이 앞에 붙는다. */
  public record StartCommand(
      Long userId,
      Long paymentMethodId,
      String orderName,
      String currency,
      List<StartItem> items) {}

  /** 주문 진행 상태. */
  public record CheckoutView(
      Long checkoutId,
      String status,
      long totalAmount,
      String currency,
      String failureCode,
      List<StepView> steps,
      Instant createdAt,
      Instant finishedAt) {}

  /** 단계 하나. {@code merchantId}가 {@code trupass}면 사용자 결제(COLLECT)다. */
  public record StepView(String type, String merchantId, String status, String errorCode) {}

  private final CheckoutStore store;
  private final CheckoutDraftService checkoutDraftService;
  private final CheckoutRunner runner;
  private final PaymentChargeService paymentChargeService;
  private final MandateAuthorizationService mandateAuthorizationService;
  private final StepUpService stepUpService;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  public CheckoutService(
      CheckoutStore store,
      CheckoutDraftService checkoutDraftService,
      CheckoutRunner runner,
      PaymentChargeService paymentChargeService,
      MandateAuthorizationService mandateAuthorizationService,
      StepUpService stepUpService,
      ApplicationEventPublisher events,
      Clock clock) {
    this.store = store;
    this.checkoutDraftService = checkoutDraftService;
    this.runner = runner;
    this.paymentChargeService = paymentChargeService;
    this.mandateAuthorizationService = mandateAuthorizationService;
    this.stepUpService = stepUpService;
    this.events = events;
    this.clock = clock;
  }

  /**
   * 주문을 만들고 진행을 뒤에서 시작한다. 바로 돌려주는 상태는 {@code IN_PROGRESS}다.
   *
   * <ul>
   *   <li>항목이 비었거나 5개를 넘거나 판매자가 겹치거나 금액이 0 이하면 {@code CHECKOUT400_1}.
   *   <li>내 ACTIVE 결제수단이 아니면 {@code PAYMENT404_2}.
   *   <li>진행 중인 주문이 있으면 {@code CHECKOUT409_3}.
   *   <li>설정된 결제사가 결제 취소를 못 하면 {@code CHECKOUT503_1}. 실패했을 때 사용자 결제를 되돌릴 수 없는 주문을 만들지 않는다.
   * </ul>
   */
  public CheckoutView start(StartCommand command) {
    validate(command);
    if (!paymentChargeService.supportsCancel()) {
      throw new GeneralException(CheckoutErrorCode.PAYMENT_CANCEL_UNSUPPORTED);
    }
    paymentChargeService.requireUsable(command.userId(), command.paymentMethodId());
    CheckoutStore.Snapshot created;
    try {
      created = store.create(command, newPublicId(), clock.instant());
    } catch (DataIntegrityViolationException e) {
      if (String.valueOf(e.getMostSpecificCause().getMessage()).contains(RUNNING_CONSTRAINT)) {
        throw new GeneralException(CheckoutErrorCode.ALREADY_RUNNING, e);
      }
      throw e;
    }
    Long checkoutId = created.checkout().getId();
    runner.runInBackground(checkoutId);
    log.info("checkout started: checkout={} items={}", checkoutId, created.items().size());
    return view(created);
  }

  /**
   * 초안을 승인하고 진행을 뒤에서 시작한다. 바로 돌려주는 상태는 {@code IN_PROGRESS}다.
   *
   * <p>승인 직전에 결제 권한을 다시 본다(그사이 폐기 · 한도 사용). 결제 권한의 승인 방식이 결제마다 패스키면 {@code X-Step-Up-Token}(동작
   * {@code CHECKOUT_APPROVE}, 대상 주문 ID)을 확인한다. 토큰은 확인하면서 쓰므로, 그 뒤 승인이 실패해도 돌아오지 않는다.
   *
   * @param stepUpToken {@code X-Step-Up-Token} 헤더 값. 패스키가 필요 없으면 무시한다
   * @throws GeneralException 내 주문이 아니면 {@code CHECKOUT404_1}, 초안이 아니면(이미 승인) {@code CHECKOUT409_1},
   *     견적이 만료됐으면 {@code CHECKOUT409_4}, 결제 권한이 바뀌었으면 {@code CHECKOUT409_5}, 진행 중인 주문이 있으면 {@code
   *     CHECKOUT409_3}, 결제 권한 문제는 {@code MANDATE404_2} · {@code MANDATE422_*}, 재확인 문제는 {@code
   *     PASSKEY*}, 결제사가 결제 취소를 못 하면 {@code CHECKOUT503_1}
   */
  public CheckoutResDTO.CheckoutProgress approve(
      Long userId, Long checkoutId, @Nullable String stepUpToken) {
    Instant now = clock.instant();
    CheckoutStore.Snapshot draft = draft(userId, checkoutId);
    Checkout checkout = draft.checkout();
    // 직접 결제하려는 것이다. 기다리던 자동 결제가 함께 결제하지 않게 먼저 멈춘다.
    events.publishEvent(new DirectCheckoutEvent(userId));
    requirePayable(checkout, now);
    Set<OfferCategory> categories = categories(draft);

    // 재확인 토큰을 쓰기 전에, 승인할 수 있는 주문인지와 승인 방식을 본다(트랜잭션 밖. 재확인 저장소는 Redis다).
    MandateAuthorizationService.Grant grant =
        authorize(userId, checkout, categories, store.usedThisMonth(userId, now), now);
    if (grant.passkeyRequired()) {
      stepUpService.require(
          userId, StepUpAction.CHECKOUT_APPROVE, String.valueOf(checkoutId), stepUpToken);
    }
    return progress(
        approve(
            checkout,
            false,
            (locked, used) -> authorize(userId, locked, categories, used, clock.instant())));
  }

  /**
   * AI 자동 결제가 초안을 승인한다. 패스키 대신, 메일로 알린 뒤 자동으로 결제하는 데 동의한 결제 권한({@code AUTO_AFTER_NOTICE})이어야 한다. 견적
   * 기한 · 한도 · 카드는 직접 승인할 때와 똑같이 다시 본다.
   *
   * @param confirm 확인을 모두 통과한 뒤, 주문을 잠근 승인 트랜잭션 안에서 부른다. 여기서 적은 것은 승인과 함께 남고, 던지면 승인하지 않는다
   * @throws GeneralException {@link #approve}와 같다. 승인 방식이 다르면 {@code MANDATE409_2}
   */
  public void approveAuto(Long userId, Long checkoutId, Runnable confirm) {
    CheckoutStore.Snapshot draft = draft(userId, checkoutId);
    requirePayable(draft.checkout(), clock.instant());
    Set<OfferCategory> categories = categories(draft);
    approve(
        draft.checkout(),
        true,
        (locked, used) -> {
          Instant now = clock.instant();
          mandateAuthorizationService.requireAutoAfterNotice(userId, categories, now);
          authorize(userId, locked, categories, used, now);
          confirm.run();
        });
  }

  private CheckoutStore.Snapshot draft(Long userId, Long checkoutId) {
    CheckoutStore.Snapshot draft =
        store
            .loadOwned(userId, checkoutId)
            .orElseThrow(() -> new GeneralException(CheckoutErrorCode.CHECKOUT_NOT_FOUND));
    if (draft.checkout().getStatus() != CheckoutStatus.DRAFT) {
      throw new GeneralException(CheckoutErrorCode.INVALID_STATUS);
    }
    return draft;
  }

  private void requirePayable(Checkout checkout, Instant now) {
    if (checkout.isExpired(now)) {
      throw new GeneralException(CheckoutErrorCode.QUOTE_EXPIRED);
    }
    if (!paymentChargeService.supportsCancel()) {
      throw new GeneralException(CheckoutErrorCode.PAYMENT_CANCEL_UNSUPPORTED);
    }
  }

  private static Set<OfferCategory> categories(CheckoutStore.Snapshot draft) {
    Set<OfferCategory> categories = EnumSet.noneOf(OfferCategory.class);
    draft.items().forEach(item -> categories.add(item.getCategory()));
    return categories;
  }

  /** 승인을 적고, 커밋된 뒤 예약 · 결제를 뒤에서 시작한다. */
  private CheckoutStore.Snapshot approve(
      Checkout checkout, boolean auto, CheckoutStore.ApprovalCheck check) {
    Long checkoutId = checkout.getId();
    CheckoutStore.Snapshot approved;
    try {
      approved = store.approve(checkout.getUserId(), checkoutId, auto, clock, check);
    } catch (DataIntegrityViolationException e) {
      if (String.valueOf(e.getMostSpecificCause().getMessage()).contains(RUNNING_CONSTRAINT)) {
        throw new GeneralException(CheckoutErrorCode.ALREADY_RUNNING, e);
      }
      throw e;
    }
    runner.runInBackground(checkoutId);
    log.info(
        "checkout approved: checkout={} total={} auto={}",
        checkoutId,
        checkout.getTotalAmount(),
        auto);
    return approved;
  }

  /**
   * 예약하지 못하고 끝난 주문이 어디서 막혔는지. 주문 결과를 알리는 트랜잭션({@code CheckoutNoticeEvent}) 안에서도 부를 수 있다.
   *
   * @param paymentError 사용자 결제 단계의 오류 코드. 결제 단계에서 막힌 것이 아니면 null
   * @param refunded 결제했다가 돌려준 돈이 있는가
   */
  public record Failure(@Nullable String paymentError, boolean refunded) {}

  public Failure failure(Long checkoutId) {
    return store.failure(checkoutId);
  }

  /** 결제 권한이 이 주문을 허락하는지. 초안을 만든 권한 · 카드와 같아야 한다. */
  private MandateAuthorizationService.Grant authorize(
      Long userId, Checkout checkout, Set<OfferCategory> categories, long used, Instant now) {
    MandateAuthorizationService.Grant grant =
        mandateAuthorizationService.authorize(
            userId,
            new Money(checkout.getTotalAmount(), checkout.getCurrency()),
            categories,
            used,
            now);
    if (!grant.mandateId().equals(checkout.getMandateId())
        || !grant.paymentMethodId().equals(checkout.getPaymentMethodId())) {
      throw new GeneralException(CheckoutErrorCode.MANDATE_CHANGED);
    }
    return grant;
  }

  /** 내 주문의 진행 상태(결제 진행 화면)와, 아직 승인 전이면 초안(승인 화면). 남의 주문이면 없는 주문과 같이 {@code CHECKOUT404_1}. */
  public CheckoutResDTO.CheckoutProgress progress(Long userId, Long checkoutId) {
    return store
        .loadOwned(userId, checkoutId)
        .map(snapshot -> progress(snapshot, checkoutDraftService.restore(snapshot)))
        .orElseThrow(() -> new GeneralException(CheckoutErrorCode.CHECKOUT_NOT_FOUND));
  }

  /**
   * 탈퇴하면 끝난 주문에서 여행자 여권 정보를 지운다(이름 · 금액은 거래 기록으로 남는다). 탈퇴 트랜잭션 안에서 돈다. 예약 중이던 주문의 것은 주문이 끝난 뒤에
   * {@link WithdrawnPassportCleaner}가 지운다.
   */
  @EventListener
  @Transactional
  public void onUserWithdrawn(UserWithdrawnEvent event) {
    store.clearPassports(List.of(event.userId()));
  }

  /** 승인한 주문의 진행 상태. 초안은 없다. */
  static CheckoutResDTO.CheckoutProgress progress(CheckoutStore.Snapshot snapshot) {
    return progress(snapshot, null);
  }

  private static CheckoutResDTO.CheckoutProgress progress(
      CheckoutStore.Snapshot snapshot, CheckoutResDTO.@Nullable CheckoutDraft draft) {
    var checkout = snapshot.checkout();
    return new CheckoutResDTO.CheckoutProgress(
        checkout.getId(),
        checkout.getStatus().name(),
        checkout.getTotalAmount(),
        checkout.getCurrency(),
        checkout.getFailureCode(),
        CheckoutDraftService.items(snapshot),
        snapshot.steps().stream()
            .map(CheckoutService::stepView)
            .map(v ->
                new CheckoutResDTO.CheckoutProgressStep(
                    v.type(), v.merchantId(), v.status(), v.errorCode()))
            .toList(),
        checkout.getCreatedAt(),
        checkout.getApprovedAt(),
        checkout.isAutoApproved(),
        checkout.getFinishedAt(),
        cancellation(checkout),
        draft);
  }

  private static CheckoutResDTO.@Nullable CheckoutCancellation cancellation(Checkout checkout) {
    return checkout.getCancelRequestedAt() == null
        ? null
        : new CheckoutResDTO.CheckoutCancellation(
            checkout.getCancelRequestedAt(),
            checkout.getCancelAgreedRefund(),
            checkout.getRefundedAmount(),
            checkout.getCancelledAt(),
            checkout.getCancelError());
  }

  /** 내 주문의 진행 상태. 남의 주문이면 없는 주문과 같이 {@code CHECKOUT404_1}. */
  public CheckoutView get(Long userId, Long checkoutId) {
    return store
        .loadOwned(userId, checkoutId)
        .map(CheckoutService::view)
        .orElseThrow(() -> new GeneralException(CheckoutErrorCode.CHECKOUT_NOT_FOUND));
  }

  private static void validate(StartCommand command) {
    List<StartItem> items = command.items();
    if (items == null || items.isEmpty() || items.size() > MAX_ITEMS) {
      throw new GeneralException(CheckoutErrorCode.INVALID_ITEMS);
    }
    Set<String> merchants = new HashSet<>();
    for (StartItem item : items) {
      if (item.merchantId() == null
          || !merchants.add(item.merchantId())
          || item.offerId() == null
          || item.amount() <= 0
          || item.quantity() <= 0) {
        throw new GeneralException(CheckoutErrorCode.INVALID_ITEMS);
      }
    }
    // 통화 형식은 Money가 확인한다.
    new Money(0, command.currency());
  }

  static String newPublicId() {
    return "co_" + UUID.randomUUID().toString().replace("-", "");
  }

  static CheckoutView view(CheckoutStore.Snapshot snapshot) {
    var checkout = snapshot.checkout();
    return new CheckoutView(
        checkout.getId(),
        checkout.getStatus().name(),
        checkout.getTotalAmount(),
        checkout.getCurrency(),
        checkout.getFailureCode(),
        snapshot.steps().stream().map(CheckoutService::stepView).toList(),
        checkout.getCreatedAt(),
        checkout.getFinishedAt());
  }

  private static StepView stepView(CheckoutStep step) {
    String error =
        step.getCompensationError() != null ? step.getCompensationError() : step.getErrorCode();
    return new StepView(
        step.getType().name(), step.getMerchantId(), step.getStatus().name(), error);
  }
}
