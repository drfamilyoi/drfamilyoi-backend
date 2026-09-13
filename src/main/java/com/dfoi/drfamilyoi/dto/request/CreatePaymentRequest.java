package com.dfoi.drfamilyoi.dto.request;

import com.fasterxml.jackson.annotation.JsonProperty;

/** {@code POST /payments}. The price is not here on purpose — it comes from config, never the client. */
public record CreatePaymentRequest(
        @JsonProperty("session_id") String sessionId,
        @JsonProperty("payment_method") String paymentMethod) {
}
