package com.dfoi.drfamilyoi.supabase;

import lombok.Getter;
import org.springframework.http.HttpStatusCode;

/**
 * PostgREST answered with an error status. {@code message} and {@code code} are
 * PostgREST's own fields when the body is its usual JSON shape (the code is the
 * Postgres SQLSTATE, e.g. {@code 23505} for a unique violation); otherwise the
 * message is the raw body and the code is empty. Surfaces as a 502 unless a
 * handler classifies it — the database said no, not the caller.
 */
@Getter
public class PostgrestException extends RuntimeException {

    private final HttpStatusCode status;
    private final String code;

    public PostgrestException(HttpStatusCode status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code == null ? "" : code;
    }
}
