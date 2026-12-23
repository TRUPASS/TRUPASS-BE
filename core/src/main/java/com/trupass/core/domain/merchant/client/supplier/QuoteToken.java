package com.trupass.core.domain.merchant.client.supplier;

import com.trupass.core.domain.merchant.exception.MerchantErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.common.Money;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 견적 번호. 공급사의 상품 번호와 견적 때의 공급사 금액 · 원화 금액을 함께 적는다({@code off_1|USD|40140|561960}).
 *
 * <p>공급사는 원화로 값을 매기지 않을 수 있다. 자리를 잡을 때 환율이 조금 달라졌다고 금액이 바뀐 것으로 보지 않도록, 공급사 금액이 견적 때와 같으면 견적 때의 원화
 * 금액을 그대로 쓴다.
 *
 * @param id 공급사의 상품 번호
 * @param price 견적 때 공급사가 부른 금액
 * @param krw 견적 때 원화로 바꾼 금액
 */
public record QuoteToken(String id, Money price, long krw) {
  private static final int MAX_LENGTH = 200;
  private static final Pattern FORMAT =
      Pattern.compile("([^|\\s]{1,150})\\|([A-Z]{3})\\|(\\d{1,15})\\|(\\d{1,15})");

  /** 이 값이 견적 번호인지. 아니면 공급사의 주문 · 예약 번호다. */
  public static boolean matches(String value) {
    return FORMAT.matcher(value).matches();
  }

  /** 우리가 만든 번호가 아니면 {@code MERCHANT404_1}. */
  public static QuoteToken parse(String value) {
    Matcher m = FORMAT.matcher(value);
    if (!m.matches()) {
      throw new GeneralException(MerchantErrorCode.OFFER_NOT_FOUND);
    }
    return new QuoteToken(
        m.group(1), new Money(Long.parseLong(m.group(3)), m.group(2)), Long.parseLong(m.group(4)));
  }

  public String encode() {
    String value = id + "|" + price.currency() + "|" + price.amount() + "|" + krw;
    if (value.length() > MAX_LENGTH || !matches(value)) {
      throw new GeneralException(MerchantErrorCode.UNAVAILABLE);
    }
    return value;
  }

  /** 공급사 금액 {@code part}의 원화 값. {@code total}을 원화 {@code krwTotal}로 결제했을 때의 비율로 바꾼다. */
  public static Money prorate(long krwTotal, Money part, Money total) {
    if (total.amount() == 0) {
      return Money.krw(0);
    }
    return Money.krw(
        BigDecimal.valueOf(krwTotal)
            .multiply(BigDecimal.valueOf(Math.min(part.amount(), total.amount())))
            .divide(BigDecimal.valueOf(total.amount()), 0, RoundingMode.HALF_UP)
            .longValueExact());
  }

  /** 지금 공급사 금액의 원화 값. 견적 때와 같은 금액이면 견적 때의 원화 금액이다. */
  public Money krwOf(Money now, UnaryOperator<Money> toKrw) {
    return now.equals(price) ? Money.krw(krw) : toKrw.apply(now);
  }
}
