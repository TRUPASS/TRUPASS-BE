package com.trupass.core.domain.merchant.client.supplier;

import java.util.regex.Pattern;

/**
 * 공급사 예약에 적을 연락처. 항공사 · 호텔의 일정 변경 안내가 이리로 온다. 여행자 연락처를 넘기지 않고 Trupass 것을 쓴다.
 *
 * @param phone 국제 형식(E.164, 예: {@code +821012345678})
 */
public record SupplierContact(String email, String phone) {
  private static final Pattern E164 = Pattern.compile("\\+[1-9]\\d{7,14}");

  public SupplierContact {
    if (email == null || !email.contains("@")) {
      throw new IllegalStateException("trupass.supplier.contact-email is required");
    }
    if (phone == null || !E164.matcher(phone).matches()) {
      throw new IllegalStateException("trupass.supplier.contact-phone must be E.164 (+82…)");
    }
  }
}
