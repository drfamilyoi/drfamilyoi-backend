package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.common.ApiResponse;
import com.dfoi.drfamilyoi.consultation.ConsultationFailure;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@Order(-1)
@RestControllerAdvice(assignableTypes = {ConsultationController.class, ConsultationJobController.class, ConsultationChatController.class, BookingController.class, ConsultationAttentionController.class, ConsultationCheckoutController.class})
public class ConsultationExceptionHandler {
    @ExceptionHandler(ConsultationFailure.class)
    public ResponseEntity<ApiResponse> failed(ConsultationFailure e) {
        return ResponseEntity.status(e.status()).body(ApiResponse.of(e.code(), e.getMessage(), e.data()));
    }
    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class})
    public ResponseEntity<ApiResponse> invalid(Exception e) {
        return ResponseEntity.badRequest().body(ApiResponse.error(4001, "invalid request"));
    }
}
