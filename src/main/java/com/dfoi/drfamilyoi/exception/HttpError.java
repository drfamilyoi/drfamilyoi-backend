package com.dfoi.drfamilyoi.exception;

import lombok.Getter;
import org.springframework.http.HttpStatus;

/**
 * A refusal with a status and a one-line reason, answered as {@code {"error": …}}.
 * The message is shown to the caller, so it must be safe to show: what is wrong
 * with the request, never what is wrong with us.
 */
@Getter
public class HttpError extends RuntimeException {

    private final HttpStatus status;

    public HttpError(HttpStatus status, String message) {
        super(message);
        this.status = status;
    }

    public static HttpError badRequest(String message) {
        return new HttpError(HttpStatus.BAD_REQUEST, message);
    }
}
