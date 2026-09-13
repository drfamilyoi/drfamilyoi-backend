package com.dfoi.drfamilyoi.payment;

/**
 * A callback that did not verify. The reason is for the log, never for the
 * caller — a gateway that can tell "bad signature" from "unknown field" gets a
 * free oracle.
 */
public class InvalidCallbackException extends RuntimeException {

    public InvalidCallbackException(String reason) {
        super(reason);
    }
}
