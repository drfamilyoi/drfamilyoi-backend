package com.dfoi.drfamilyoi.dto.request;

/** The client retains id and exact content across retries. Actor is never supplied here. */
public record ConsultationMessageRequest(String id, String content, String messageType) { }
