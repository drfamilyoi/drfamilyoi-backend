package com.dfoi.drfamilyoi.dto.request;

import java.util.List;

/**
 * The client retains id, exact content and attachment ids across retries. Actor is never supplied here.
 * {@code attachmentIds} (DFOI-335, migration 085): rows the sender already uploaded to
 * {@code consultation-attachments}; 1–5 makes an ATTACHMENT message whose caption may be empty.
 */
public record ConsultationMessageRequest(String id, String content, String messageType, List<String> attachmentIds) {
    public ConsultationMessageRequest(String id, String content, String messageType) {
        this(id, content, messageType, null);
    }
}
