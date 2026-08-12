package com.dfoi.drfamilyoi.exception;

import lombok.Getter;

@Getter
public class AppException extends RuntimeException {

    private final ErrorCode errorCode;

    /**
     * Constructs a new AppException with the specified ErrorCode.
     * Uses the default message defined within the ErrorCode.
     *
     * @param errorCode the predefined application error code
     */
    public AppException(ErrorCode errorCode) {
        super(errorCode.getMessage());
        this.errorCode = errorCode;
    }

    /**
     * Constructs a new AppException with the specified ErrorCode and a custom message.
     * Use this to override the default ErrorCode message with specific contextual information.
     *
     * @param errorCode     the predefined application error code
     * @param customMessage detailed custom message describing the specific error context
     */
    public AppException(ErrorCode errorCode, String customMessage) {
        super(customMessage);
        this.errorCode = errorCode;
    }

    /**
     * Constructs a new AppException with the specified ErrorCode and an underlying root cause.
     * Use this when wrapping lower-level exceptions (e.g., database failures, external service errors).
     *
     * @param errorCode the predefined application error code
     * @param cause     the original exception that caused this error
     */
    public AppException(ErrorCode errorCode, Throwable cause) {
        super(errorCode.getMessage(), cause);
        this.errorCode = errorCode;
    }
}
