package com.dfoi.drfamilyoi.exception;

import com.dfoi.drfamilyoi.common.ApiResponse;
import com.dfoi.drfamilyoi.supabase.PostgrestException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

import java.util.LinkedHashMap;
import java.util.Map;

@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(AppException.class)
    public ResponseEntity<ApiResponse> handleAppException(AppException ex) {
        ErrorCode errorCode = ex.getErrorCode();
        return ResponseEntity
                .status(errorCode.getHttpStatus())
                .body(ApiResponse.error(errorCode.getCode(), ex.getMessage()));
    }

    @ExceptionHandler(HttpError.class)
    public ResponseEntity<Map<String, String>> handleHttpError(HttpError ex) {
        return ResponseEntity.status(ex.getStatus()).body(Map.of("error", ex.getMessage()));
    }

    @ExceptionHandler(AiQuotaExhausted.class)
    public ResponseEntity<Map<String, Object>> handleAiQuota(AiQuotaExhausted ex) {
        var r = ex.getReservation();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", ex.getMessage());
        body.put("code", AiQuotaExhausted.CODE);
        body.put("pool", r.pool());
        body.put("period", r.period());
        body.put("limit", r.limit());
        body.put("resetsAt", r.resetsAt());
        body.put("plan", r.plan());
        body.put("upgradeTo", r.upgradeTo());
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).body(body);
    }

    // Never log the message of these: it can quote the body, which is health data.
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Map<String, String>> handleUnreadable(HttpMessageNotReadableException ex) {
        log.debug("[bad request] {}", ex.getClass().getSimpleName());
        return ResponseEntity.badRequest().body(Map.of("error", "malformed request body"));
    }

    @ExceptionHandler({MethodArgumentTypeMismatchException.class, MissingServletRequestParameterException.class})
    public ResponseEntity<Map<String, String>> handleBadParameter(Exception ex) {
        log.debug("[bad request] {}", ex.getClass().getSimpleName());
        return ResponseEntity.badRequest().body(Map.of("error", "invalid parameter"));
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<Map<String, String>> handleMaxUploadSize() {
        return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE)
                .body(Map.of("error", "File exceeds 20 MB"));
    }

    // PostgREST refused or failed: the database said no, not the caller. 502 so
    // a gateway retrying a webhook is told to try again, and the message is
    // PostgREST's own (RLS refusals and constraint names are useful to the client).
    @ExceptionHandler(PostgrestException.class)
    public ResponseEntity<Map<String, String>> handlePostgrest(PostgrestException ex) {
        log.warn("[postgrest] {} {}", ex.getStatus(), ex.getMessage());
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(Map.of("error", ex.getMessage()));
    }

    // Anything unexpected. Logged with the stack trace, answered without it: an
    // exception message can carry an upstream body, a key, or a path, none of
    // which belong in a response.
    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, String>> handleAll(Exception ex) throws Exception {
        // Spring's own 4xx (404 no route, 405, 400 bad body) and security's
        // 403 already know their status; rethrowing hands them to the default
        // resolvers instead of turning every one into a 500.
        if (ex instanceof ErrorResponse || ex instanceof AccessDeniedException) throw ex;
        log.error("[unhandled]", ex);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Map.of("error", "internal error"));
    }
}
