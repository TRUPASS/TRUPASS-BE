package com.trupass.mockmerchant;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 예약번호 {@code bk_<판매자>_<통화>_<금액>_<확정 시각(초)>_<무작위 8자>}. 금액과 시각은 36진수다. 서버를 다시 띄워 예약을 잃어도 번호만으로 취소할 수
 * 있게 담아 둔다. 가짜 판매자라 번호를 꾸며 낼 수 있어도 문제가 되지 않는다.
 */
record BookingNo(String merchantId, String currency, long amount, Instant confirmedAt) {
  private static final Pattern FORMAT =
      Pattern.compile("bk_([A-Z]+)_([A-Z]{3})_([0-9a-z]{1,12})_([0-9a-z]{1,8})_[0-9a-f]{8}");

  static String issue(String merchantId, long amount, String currency, Instant confirmedAt) {
    return String.join(
        "_",
        "bk",
        merchantId,
        currency,
        Long.toString(amount, 36),
        Long.toString(confirmedAt.getEpochSecond(), 36),
        UUID.randomUUID().toString().substring(0, 8));
  }

  static Optional<BookingNo> parse(String bookingId) {
    Matcher m = FORMAT.matcher(bookingId);
    return m.matches()
        ? Optional.of(
            new BookingNo(
                m.group(1),
                m.group(2),
                Long.parseLong(m.group(3), 36),
                Instant.ofEpochSecond(Long.parseLong(m.group(4), 36))))
        : Optional.empty();
  }
}
