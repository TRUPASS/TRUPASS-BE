package com.trupass.core.domain.mandate.service;

import com.trupass.core.domain.mandate.dto.MandateReqDTO;
import com.trupass.core.domain.mandate.dto.MandateResDTO;
import com.trupass.core.domain.mandate.entity.enums.AllowedItem;
import com.trupass.core.domain.passkey.dto.StepUpResDTO;
import com.trupass.core.domain.passkey.service.PasskeyService;
import com.trupass.core.domain.payment.dto.PaymentMethodResDTO;
import com.trupass.core.domain.payment.service.PaymentMethodService;
import com.trupass.core.domain.user.dto.UserResDTO;
import com.trupass.core.domain.user.service.UserService;
import com.trupass.core.global.security.LoginSessions;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.springframework.stereotype.Service;

/**
 * 결제 권한 서명 준비. 권한 증명서 원문을 만들고, 그 원문의 해시를 challenge로 하는 패스키 서명 옵션을 돌려준다.
 *
 * <p>DB에는 아무것도 저장하지 않는다. 서명 요청은 Redis에 잠깐 두고({@link MandateSigningRequestStore}), 결제 권한 등록에서 한 번 꺼내
 * 서명을 검증한다. Redis 호출이 DB 트랜잭션에 들어가지 않게 트랜잭션을 열지 않는다.
 */
@Service
public class MandateSigningService {
  private final UserService userService;
  private final PaymentMethodService paymentMethodService;
  private final PasskeyService passkeyService;
  private final MandateSigningRequestStore signingRequestStore;
  private final Clock clock;

  public MandateSigningService(
      UserService userService,
      PaymentMethodService paymentMethodService,
      PasskeyService passkeyService,
      MandateSigningRequestStore signingRequestStore,
      Clock clock) {
    this.userService = userService;
    this.paymentMethodService = paymentMethodService;
    this.passkeyService = passkeyService;
    this.signingRequestStore = signingRequestStore;
    this.clock = clock;
  }

  /**
   * 확인 순서: 회원 → 결제수단(PAYMENT404_2) → 유효기간(MANDATE400_1) → 패스키(PASSKEY403_1 · PASSKEY503_2) → 로그인
   * 세션(COMMON401_1). 모두 통과해야 서명 요청을 저장한다(Redis 장애면 MANDATE503_1).
   */
  public MandateResDTO.SigningOptions prepare(Long userId, MandateReqDTO.SigningOptions request) {
    UserResDTO.Me me = userService.getMe(userId);
    PaymentMethodResDTO.PaymentMethodInfo card =
        paymentMethodService.activeCard(userId, request.paymentMethodId());
    Instant now = clock.instant();
    MandateValidity validity = MandateValidity.of(request.termType(), request.validUntil(), now);

    MandateDocument document =
        new MandateDocument(
            holderName(me),
            me.email(),
            card.cardCompany(),
            card.cardLast4(),
            request.perPaymentLimit(),
            request.monthlyLimit(),
            allowedItems(request),
            validity.validFrom(),
            validity.validUntil(),
            request.approvalMode());
    MandatePayload payload =
        MandatePayload.of(
            MandatePayload.newSigningRequestId(), userId, card.paymentMethodId(), now, document);

    StepUpResDTO.RequestOptions publicKey =
        passkeyService.authenticationOptions(userId, payload.challenge());
    String sessionId = LoginSessions.id();
    signingRequestStore.save(
        userId,
        new MandateSigningRequestStore.SigningRequest(
            payload.signingRequestId(),
            sessionId,
            card.paymentMethodId(),
            now,
            payload.json(),
            document,
            request.termType()));

    return new MandateResDTO.SigningOptions(
        payload.signingRequestId(),
        MandateResDTO.Document.from(document),
        payload.json(),
        publicKey,
        now.plus(signingRequestStore.ttl()));
  }

  /** 발급 대상 이름. Google 계정 이름 → 닉네임 → 이메일 순으로 처음 있는 값. */
  static String holderName(UserResDTO.Me me) {
    return Stream.of(me.name(), me.nickname(), me.email())
        .filter(value -> value != null && !value.isBlank())
        .findFirst()
        .orElse("회원");
  }

  private static List<AllowedItem> allowedItems(MandateReqDTO.SigningOptions request) {
    List<AllowedItem> items = new ArrayList<>();
    if (Boolean.TRUE.equals(request.allowFlight())) {
      items.add(AllowedItem.FLIGHT);
    }
    if (Boolean.TRUE.equals(request.allowStay())) {
      items.add(AllowedItem.STAY);
    }
    if (Boolean.TRUE.equals(request.allowExperience())) {
      items.add(AllowedItem.EXPERIENCE);
    }
    return items;
  }
}
