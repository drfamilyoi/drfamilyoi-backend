package com.dfoi.drfamilyoi.dto.request;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.math.BigDecimal;

/** {@code POST /withdrawals}. The pharmacist is the token holder, never a field here. */
public record WithdrawalRequest(
        BigDecimal amount,
        @JsonProperty("bank_name") String bankName,
        @JsonProperty("bank_account_number") String bankAccountNumber,
        @JsonProperty("bank_account_name") String bankAccountName) {
}
