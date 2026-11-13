package com.dfoi.drfamilyoi.jobs;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

/**
 * DFOI-361 "Đã uống ___": tells a member's caregivers the member just took a dose — the positive side of
 * {@link MissedDoseJob}. The app writes medication_logs itself from several screens, so the database notices:
 * {@code claim_dose_taken_alerts()} (migration 115) stamps each new TAKEN dose once and returns one row per
 * caregiver still in the group, never the person who tapped "Đã uống". pg_cron calls this every minute.
 *
 * Every row goes into the inbox; the push only when the caregiver has a token and has not turned off
 * "Nhắc uống thuốc" ({@code push}). A crash between the claim and the send loses those notifications rather than
 * repeating them, like the missed-dose job.
 */
@Service
public class DoseTakenJob {

    private static final Logger log = LoggerFactory.getLogger(DoseTakenJob.class);
    private static final ParameterizedTypeReference<List<DoseTaken>> ROWS = new ParameterizedTypeReference<>() {};
    public static final String TYPE = "DOSE_TAKEN";
    // Exists in every APK since BE #86; the default FCM channel would ring like a dose alarm.
    static final String CHANNEL = "general";

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record DoseTaken(
            @JsonProperty("log_id") String logId,
            @JsonProperty("patient_id") String patientId,
            @JsonProperty("patient_name") String patientName,
            @JsonProperty("caregiver_id") String caregiverId,
            @JsonProperty("caregiver_fcm") String caregiverFcm,
            boolean push,
            String medicine,
            String dosage,
            @JsonProperty("schedule_id") String scheduleId,
            @JsonProperty("taken_hhmm") String takenHhmm) {
    }

    public record Outcome(int claimed, int pushed, int inboxOnly, int dead, int failed) {
    }

    private final SupabaseClients supabase;
    private final FcmClient fcm;
    private final Inbox inbox;

    public DoseTakenJob(SupabaseClients supabase, FcmClient fcm, Inbox inbox) {
        this.supabase = supabase;
        this.fcm = fcm;
        this.inbox = inbox;
    }

    public static String title(DoseTaken r) {
        return "Đã uống " + r.medicine();
    }

    /** {@code {member} đã uống {medicine} {dosage} lúc {HH:mm}.} — the ticket's text; no dosage, no double space. */
    public static String body(DoseTaken r) {
        String dosage = r.dosage() == null || r.dosage().isBlank() ? "" : " " + r.dosage().trim();
        return r.patientName() + " đã uống " + r.medicine() + dosage + " lúc " + r.takenHhmm() + ".";
    }

    /** @throws com.dfoi.drfamilyoi.supabase.PostgrestException when the claim fails */
    public Outcome run() {
        List<DoseTaken> rows = supabase.asAdmin().post()
                .uri("/rest/v1/rpc/claim_dose_taken_alerts")
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of())
                .retrieve().body(ROWS);
        if (rows == null) rows = List.of();

        int pushed = 0, inboxOnly = 0, dead = 0, failed = 0;
        for (DoseTaken r : rows) {
            Map<String, String> data = Map.of("type", TYPE, "patientId", r.patientId(), "scheduleId", r.scheduleId(),
                    "logId", r.logId(), "recipientId", r.caregiverId());
            try {
                String token = r.caregiverFcm();
                if (r.push() && token != null && !token.isBlank()) {
                    // FcmClient records the inbox row itself (recipientId), sent or not.
                    if (fcm.send(new Notification(token, title(r), body(r), data, CHANNEL))) pushed++;
                    else dead++;
                } else {
                    inbox.record(r.caregiverId(), null, title(r), body(r), data);
                    inboxOnly++;
                }
            } catch (RuntimeException e) {
                failed++;
                log.error("[jobs/dose-taken] send failed for log {}: {}", r.logId(), e.getMessage());
            }
        }
        return new Outcome(rows.size(), pushed, inboxOnly, dead, failed);
    }
}
