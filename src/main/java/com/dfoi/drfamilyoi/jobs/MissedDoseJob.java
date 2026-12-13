package com.dfoi.drfamilyoi.jobs;

import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

import java.util.List;
import java.util.Map;

/**
 * Tells caregivers a patient is 30 minutes late with a dose (DFOI-44).
 *
 * {@code claim_missed_dose_alerts()} (migration 039) flips overdue PENDING logs
 * to MISSED and stamps {@code alerted_at} in one statement, so a dose is claimed
 * once and never alerts twice. Like the reminders job, a crash between the claim
 * and the push loses that push rather than repeating it.
 */
@Service
public class MissedDoseJob {

    private static final Logger log = LoggerFactory.getLogger(MissedDoseJob.class);
    private static final ParameterizedTypeReference<List<MissedDose>> ROWS = new ParameterizedTypeReference<>() {};
    static final String CHANNEL = "missed_doses";
    static final int OVERDUE_MINUTES = 30;

    /** One row per (missed log x caregiver with an FCM token). */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record MissedDose(
            @JsonProperty("log_id") String logId,
            @JsonProperty("patient_id") String patientId,
            @JsonProperty("patient_name") String patientName,
            @JsonProperty("caregiver_id") String caregiverId,
            @JsonProperty("caregiver_fcm") String caregiverFcm,
            String medicine,
            String dosage,
            @JsonProperty("due_time") String dueTime,
            @JsonProperty("minutes_late") int minutesLate) {
    }

    public record Outcome(int claimed, int sent, int dead, int failed) {
    }

    private final SupabaseClients supabase;
    private final FcmClient fcm;

    public MissedDoseJob(SupabaseClients supabase, FcmClient fcm) {
        this.supabase = supabase;
        this.fcm = fcm;
    }

    public static String body(MissedDose r) {
        String time = r.dueTime().length() > 5 ? r.dueTime().substring(0, 5) : r.dueTime();
        String dosage = r.dosage() == null || r.dosage().isBlank() ? "" : " (" + r.dosage() + ")";
        return r.patientName() + " chưa uống " + r.medicine() + dosage + " lúc " + time
                + ", đã trễ " + r.minutesLate() + " phút.";
    }

    /** @throws com.dfoi.drfamilyoi.supabase.PostgrestException when the claim fails */
    public Outcome run() {
        List<MissedDose> rows = supabase.asAdmin().post()
                .uri("/rest/v1/rpc/claim_missed_dose_alerts")
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("p_overdue_minutes", OVERDUE_MINUTES))
                .retrieve().body(ROWS);
        if (rows == null) rows = List.of();

        int sent = 0, dead = 0, failed = 0;
        for (MissedDose r : rows) {
            try {
                // A host may have removed this member after the batch was claimed.
                // Resolve current membership and token again; failures never send cached data.
                JsonNode target = supabase.asAdmin().post().uri("/rest/v1/rpc/family_alert_target")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(Map.of("p_caregiver", r.caregiverId(), "p_patient", r.patientId(), "p_log", r.logId()))
                        .retrieve().body(JsonNode.class);
                if (target == null || target.isNull()) continue;
                String token = target.asString();
                if (token == null || token.isBlank()) continue;
                boolean ok = fcm.send(new Notification(token, "Nhắc nhở gia đình", "Mở ứng dụng để xem nhắc nhở của nhóm hiện tại.",
                        Map.of("type", "MISSED_DOSE", "patientId", r.patientId(), "logId", r.logId(),
                                "recipientId", r.caregiverId()), CHANNEL));
                if (ok) sent++; else dead++;
            } catch (RuntimeException e) {
                failed++;
                log.error("[jobs/missed-doses] send failed for log {}: {}", r.logId(), e.getMessage());
            }
        }
        return new Outcome(rows.size(), sent, dead, failed);
    }
}
