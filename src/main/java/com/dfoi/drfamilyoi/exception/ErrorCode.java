package com.dfoi.drfamilyoi.exception;

import lombok.Getter;
import org.springframework.http.HttpStatus;

@Getter
public enum ErrorCode {
    // General / Common Errors (1000 - 1099)
    UNCATEGORIZED_EXCEPTION(9999, "Uncategorized error occurred", HttpStatus.INTERNAL_SERVER_ERROR),
    INVALID_KEY(1001, "Invalid message key", HttpStatus.BAD_REQUEST),
    INVALID_REQUEST(1002, "Invalid request payload or parameters", HttpStatus.BAD_REQUEST),
    RESOURCE_NOT_FOUND(1003, "Requested resource not found", HttpStatus.NOT_FOUND),
    METHOD_NOT_ALLOWED(1004, "HTTP method not supported", HttpStatus.METHOD_NOT_ALLOWED),
    INTERNAL_SERVER_ERROR(1005, "Internal server error", HttpStatus.INTERNAL_SERVER_ERROR),

    // Authentication & Authorization (1100 - 1199)
    UNAUTHENTICATED(1101, "Unauthenticated user", HttpStatus.UNAUTHORIZED),
    UNAUTHORIZED(1102, "You do not have permission to access this resource", HttpStatus.FORBIDDEN),
    INVALID_TOKEN(1103, "Invalid or malformed authentication token", HttpStatus.UNAUTHORIZED),
    EXPIRED_TOKEN(1104, "Authentication token has expired", HttpStatus.UNAUTHORIZED),
    USER_NOT_EXISTED(1105, "User does not exist", HttpStatus.NOT_FOUND),
    USER_EXISTED(1106, "User already exists", HttpStatus.BAD_REQUEST),
    USER_DISABLED(1107, "User account is disabled", HttpStatus.FORBIDDEN);

//    // Medication & Health (2000 - 2099)
//    MEDICATION_PLAN_NOT_FOUND(2001, "Medication plan not found", HttpStatus.NOT_FOUND),
//    PRESCRIPTION_NOT_FOUND(2002, "Prescription not found", HttpStatus.NOT_FOUND),
//    HEALTH_PROFILE_NOT_FOUND(2003, "Health profile not found", HttpStatus.NOT_FOUND),
//
//    // Payment & Wallet (3000 - 3099)
//    WALLET_NOT_FOUND(3001, "Wallet not found", HttpStatus.NOT_FOUND),
//    INSUFFICIENT_BALANCE(3002, "Insufficient wallet balance", HttpStatus.BAD_REQUEST),
//    PAYMENT_FAILED(3003, "Payment processing failed", HttpStatus.BAD_REQUEST),
//    WITHDRAW_REQUEST_NOT_FOUND(3004, "Withdraw request not found", HttpStatus.NOT_FOUND),
//
//    // Consultation & Chat (4000 - 4099)
//    SESSION_NOT_FOUND(4001, "Consultation session not found", HttpStatus.NOT_FOUND),
//    SESSION_CLOSED(4002, "Consultation session is closed", HttpStatus.BAD_REQUEST);

    private final int code;
    private final String message;
    private final HttpStatus httpStatus;

    ErrorCode(int code, String message, HttpStatus httpStatus) {
        this.code = code;
        this.message = message;
        this.httpStatus = httpStatus;
    }
}
