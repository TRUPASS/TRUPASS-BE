package com.trupass.mockmerchant.model;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 견적 요청. 검색에서 고른 상품을 이 판매자에서 그 금액으로 팔 수 있는지 묻는다. Mock 판매자는 요청 금액을 그대로 받아 견적을 낸다.
 *
 * @param title 상품 이름(예: "대한항공 KE723 · KE724").
 * @param amount 전체 인원 · 전체 기간 금액(통화 최소 단위).
 * @param currency ISO 4217 통화 코드.
 */
public record CreateQuoteRequest(
    @NotBlank @Size(max = 200) String title,
    @NotNull @Min(1) Long amount,
    @NotBlank @Pattern(regexp = "[A-Z]{3}") String currency) {}
