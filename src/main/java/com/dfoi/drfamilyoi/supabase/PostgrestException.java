package com.dfoi.drfamilyoi.supabase;

import lombok.Getter;
import org.springframework.http.HttpStatusCode;

/**
 * PostgREST answered with an error status. The message is PostgREST's own
 * {@code message} field when the body is its usual JSON shape, otherwise the
 * raw body. Surfaces as a 502 — the database said no, not the caller.
 */
@Getter
public class PostgrestException extends RuntimeException {

    private final HttpStatusCode status;

    public PostgrestException(HttpStatusCode status, String message) {
        super(message);
        this.status = status;
    }
}
