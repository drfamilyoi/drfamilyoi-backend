package com.dfoi.drfamilyoi.payment;

/**
 * DFOI-309 (BR-new-14): one bank transfer to a pharmacist. The payout id is the idempotency key: transferring the
 * same payout twice must not pay twice. A real bank/payout API is a second implementation of this interface.
 */
public interface PayoutGateway {

    record Request(String payoutId, long netVnd, String bankBin, String accountNumber, String holderName) { }

    record Transfer(String reference) { }

    /** @throws PayoutFailedException when the transfer did not happen */
    Transfer transfer(Request request);
}
