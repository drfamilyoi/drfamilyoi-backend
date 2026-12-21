package com.dfoi.drfamilyoi.service;

import com.dfoi.drfamilyoi.consultation.ConsultationRpc;
import com.dfoi.drfamilyoi.jobs.FcmClient;
import com.dfoi.drfamilyoi.jobs.Notification;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

@Service
public class PharmacistDutyReminderService {
    public static final String TYPE = "PHARMACIST_DUTY_CONFIRM";
    private static final Logger log = LoggerFactory.getLogger(PharmacistDutyReminderService.class);
    private final ConsultationRpc rpc;
    private final FcmClient fcm;

    public PharmacistDutyReminderService(ConsultationRpc rpc, FcmClient fcm) {
        this.rpc = rpc;
        this.fcm = fcm;
    }

    public int run() {
        JsonNode reminders = rpc.call("claim_pharmacist_duty_reminders", Map.of());
        AtomicInteger sent = new AtomicInteger();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (JsonNode row : reminders) executor.execute(() -> {
                if (send(row)) sent.incrementAndGet();
            });
        }
        return sent.get();
    }

    private boolean send(JsonNode row) {
        try {
            Instant expiresAt = Instant.parse(row.path("expiresAt").asString());
            if (!Instant.now().isBefore(expiresAt)) return false;
            return fcm.send(new Notification(row.path("token").asString(), "Xác nhận vẫn đang trực",
                    "Yêu cầu mới đang tạm dừng. Mở Ca trực để xác nhận trước khi ca kết thúc.",
                    Map.of("type", TYPE, "recipientId", row.path("recipientId").asString(),
                            "expiresAt", expiresAt.toString()),
                    ConsultationNotificationService.CHANNEL, expiresAt), false);
        } catch (RuntimeException e) {
            log.warn("[pharmacist-duty] reminder failed: {}", e.getClass().getSimpleName());
            return false;
        }
    }
}
