package com.dfoi.drfamilyoi.payment;

public class PayoutFailedException extends RuntimeException {
    public PayoutFailedException(String reason) {
        super(reason);
    }
}
