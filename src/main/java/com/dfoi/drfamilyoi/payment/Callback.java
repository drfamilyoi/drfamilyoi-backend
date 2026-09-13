package com.dfoi.drfamilyoi.payment;

/**
 * What the rest of the server needs out of a gateway callback, in our own
 * units: {@code ref} is the payment id we generated, {@code amount} is plain VND.
 */
public record Callback(String ref, long amount, String txnId, boolean paid) {
}
