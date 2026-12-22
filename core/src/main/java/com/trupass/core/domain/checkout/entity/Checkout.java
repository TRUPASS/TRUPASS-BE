package com.trupass.core.domain.checkout.entity;

import com.trupass.core.domain.checkout.entity.enums.CheckoutStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/** 주문 한 건. 단계(HOLD → COLLECT → PAY → CONFIRM)는 {@link CheckoutStep}에 있다. */
@Entity
@Table(name = "checkouts")
public class Checkout {
  private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
  private static final DateTimeFormatter ORDER_DATE = DateTimeFormatter.ofPattern("yyyyMMdd");

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  /** 외부 호출 멱등키에 쓰는 번호. */
  @Column(name = "public_id", nullable = false, length = 40)
  private String publicId;

  @Column(name = "user_id", nullable = false)
  private Long userId;

  @Column(name = "payment_method_id", nullable = false)
  private Long paymentMethodId;

  /** 결제사(mock | toss). 결제 결과를 아는 곳이라, 같은 결제사 설정일 때만 진행한다. */
  @Column(name = "payment_provider", nullable = false, length = 16)
  private String paymentProvider;

  /** PG 결제에 보내는 주문 이름(예: "오사카 2박 항공 · 숙소"). */
  @Column(name = "order_name", nullable = false, length = 100)
  private String orderName;

  @Column(name = "total_amount", nullable = false)
  private long totalAmount;

  @Column(nullable = false, length = 3)
  private String currency;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 24)
  private CheckoutStatus status;

  /** 실패한 단계의 에러 코드. */
  @Column(name = "failure_code", length = 32)
  private String failureCode;

  @Column(name = "lease_until")
  private Instant leaseUntil;

  /** 진행을 맡은 실행자의 토큰. 상태를 기록할 때마다 같은지 확인한다(펜싱). */
  @Column(name = "lease_owner", length = 36)
  private String leaseOwner;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt;

  @Column(name = "finished_at")
  private Instant finishedAt;

  /** 초안을 만든 검색. 엔진만으로 만든 주문은 비어 있다. */
  @Column(name = "search_id")
  private Long searchId;

  @Column(name = "search_version_no")
  private Integer searchVersionNo;

  /** 이 주문을 허락한 결제 권한. */
  @Column(name = "mandate_id")
  private Long mandateId;

  /** 판매자 견적이 만료되는 시각. 지나면 승인하지 못한다. */
  @Column(name = "expires_at")
  private Instant expiresAt;

  /** 사용자가 승인한 시각. 결제 권한 월 한도를 이 시각으로 센다. */
  @Column(name = "approved_at")
  private Instant approvedAt;

  /** 판매자에게 여행자 개인정보를 제공하는 데 동의한 시각. */
  @Column(name = "personal_info_agreed_at")
  private Instant personalInfoAgreedAt;

  protected Checkout() {}

  /** 주문 초안. 사용자가 승인하면({@link #approve}) 진행을 시작한다. */
  public static Checkout draft(
      String publicId,
      Long userId,
      Long paymentMethodId,
      String paymentProvider,
      Long mandateId,
      Long searchId,
      int searchVersionNo,
      String orderName,
      long totalAmount,
      String currency,
      Instant expiresAt,
      Instant now) {
    Checkout checkout =
        new Checkout(
            publicId,
            userId,
            paymentMethodId,
            paymentProvider,
            orderName,
            totalAmount,
            currency,
            now);
    checkout.status = CheckoutStatus.DRAFT;
    checkout.mandateId = mandateId;
    checkout.searchId = searchId;
    checkout.searchVersionNo = searchVersionNo;
    checkout.expiresAt = expiresAt;
    checkout.personalInfoAgreedAt = now;
    return checkout;
  }

  public Checkout(
      String publicId,
      Long userId,
      Long paymentMethodId,
      String paymentProvider,
      String orderName,
      long totalAmount,
      String currency,
      Instant now) {
    this.publicId = publicId;
    this.userId = userId;
    this.paymentMethodId = paymentMethodId;
    this.paymentProvider = paymentProvider;
    this.orderName = orderName;
    this.totalAmount = totalAmount;
    this.currency = currency;
    this.status = CheckoutStatus.IN_PROGRESS;
    this.createdAt = now;
    this.updatedAt = now;
  }

  /** 사용자가 승인했다. 진행을 시작한다. 초안이 아니면 부르는 쪽이 먼저 막는다. */
  public void approve(String paymentProvider, Instant now) {
    if (status != CheckoutStatus.DRAFT) {
      throw new IllegalStateException("checkout " + id + " is " + status);
    }
    this.status = CheckoutStatus.IN_PROGRESS;
    // 초안을 만든 뒤 설정이 바뀌었을 수 있다. 실제로 결제할 결제사를 적는다.
    this.paymentProvider = paymentProvider;
    this.approvedAt = now;
    this.updatedAt = now;
  }

  /** 견적 유효시간이 지났는가. */
  public boolean isExpired(Instant now) {
    return expiresAt != null && !now.isBefore(expiresAt);
  }

  /** 앞으로 가는 단계가 실패했다. 지금부터 성공한 단계를 되돌린다. */
  public void startCompensation(String failureCode, Instant now) {
    this.status = CheckoutStatus.COMPENSATING;
    this.failureCode = failureCode;
    this.updatedAt = now;
  }

  /** 끝났다(완료 · 되돌림 · 수동 확인 필요). 잡고 있던 진행을 놓는다. */
  public void finish(CheckoutStatus status, Instant now) {
    this.status = status;
    this.leaseUntil = null;
    this.leaseOwner = null;
    this.updatedAt = now;
    this.finishedAt = now;
  }

  /** 원장이 맞지 않아 수동 확인으로 끝낸다. 앞서 실패한 단계가 있으면 그 코드를 남긴다. */
  public void finishUnsettled(String failureCode, Instant now) {
    finish(CheckoutStatus.NEEDS_MANUAL_REVIEW, now);
    if (this.failureCode == null) {
      this.failureCode = failureCode;
    }
  }

  /** 완료된 뒤 결제가 우리 밖에서 취소됐다. 예약은 남아 있으니 사람이 확인한다. 끝난 시각은 그대로 둔다. */
  public void paymentCancelledOutside(String failureCode, Instant now) {
    if (status != CheckoutStatus.COMPLETED) {
      throw new IllegalStateException("checkout " + id + " is " + status);
    }
    this.status = CheckoutStatus.NEEDS_MANUAL_REVIEW;
    this.failureCode = failureCode;
    this.updatedAt = now;
  }

  public void touch(Instant now) {
    this.updatedAt = now;
  }

  public boolean isRunning() {
    return status == CheckoutStatus.IN_PROGRESS || status == CheckoutStatus.COMPENSATING;
  }

  /** 화면에 보여 줄 주문번호. {@code TP-}{승인한 한국 날짜 yyyyMMdd}{@code -}{id, 네 자리 이상}. 승인 전이면 만든 날짜를 쓴다. */
  public String orderNo() {
    Instant at = approvedAt == null ? createdAt : approvedAt;
    return "TP-" + ORDER_DATE.format(at.atZone(SEOUL)) + "-" + String.format("%04d", id);
  }

  public Long getId() {
    return id;
  }

  public String getPublicId() {
    return publicId;
  }

  public Long getUserId() {
    return userId;
  }

  public Long getPaymentMethodId() {
    return paymentMethodId;
  }

  public String getPaymentProvider() {
    return paymentProvider;
  }

  public String getOrderName() {
    return orderName;
  }

  public long getTotalAmount() {
    return totalAmount;
  }

  public String getCurrency() {
    return currency;
  }

  public CheckoutStatus getStatus() {
    return status;
  }

  public String getFailureCode() {
    return failureCode;
  }

  public Instant getLeaseUntil() {
    return leaseUntil;
  }

  public String getLeaseOwner() {
    return leaseOwner;
  }

  public Long getSearchId() {
    return searchId;
  }

  public Integer getSearchVersionNo() {
    return searchVersionNo;
  }

  public Long getMandateId() {
    return mandateId;
  }

  public Instant getExpiresAt() {
    return expiresAt;
  }

  public Instant getApprovedAt() {
    return approvedAt;
  }

  public Instant getPersonalInfoAgreedAt() {
    return personalInfoAgreedAt;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }

  public Instant getUpdatedAt() {
    return updatedAt;
  }

  public Instant getFinishedAt() {
    return finishedAt;
  }
}
