package com.dfoi.drfamilyoi.payment;

/**
 * What the rest of the server needs out of a gateway callback or status query, in our
 * own units: {@code ref} is our payment reference ({@code payments.reference}),
 * {@code amount} is plain VND.
 */
public record Callback(String ref, long amount, String txnId, Outcome outcome) {

    public enum Outcome { PAID, PENDING, FAILED, CANCELLED }

    public Callback(String ref, long amount, String txnId, boolean paid) {
        this(ref, amount, txnId, paid ? Outcome.PAID : Outcome.FAILED);
    }

    public boolean paid() {
        return outcome == Outcome.PAID;
    }
}
