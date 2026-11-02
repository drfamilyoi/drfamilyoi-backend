package com.dfoi.drfamilyoi.jobs;

import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;

/**
 * Scheduled work — the things that have to happen while the app is closed.
 *
 * An HTTP endpoint rather than {@code @Scheduled} on purpose: Render's free tier
 * spins the service down when idle, so an in-process timer simply stops. An
 * endpoint can be called by whatever scheduler you actually have (Supabase
 * pg_cron, Render Cron, an external pinger) and the call doubles as the thing
 * that wakes the service up.
 *
 * Not a user endpoint, so no bearer token. A shared secret in a header is the
 * whole authentication — see {@link #cronAuthorised}.
 */
@Service
public class ReminderJob {

    private static final Logger log = LoggerFactory.getLogger(ReminderJob.class);
    private static final ParameterizedTypeReference<List<DueReminder>> DUE = new ParameterizedTypeReference<>() {};

    /** One row from {@code claim_due_reminders()}. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record DueReminder(
            @JsonProperty("log_id") String logId,
            @JsonProperty("patient_id") String patientId,
            @JsonProperty("fcm_token") String fcmToken,
            String medicine,
            String dosage,
            @JsonProperty("due_time") String dueTime) {
    }

    /** What a run did. */
    public record Outcome(int claimed, int sent, int dead, int failed) {
    }

    public record Text(String title, String body) {
    }

    private final SupabaseClients supabase;
    private final FcmClient fcm;
    private final JobsProperties props;
    private final Inbox inbox;

    public ReminderJob(SupabaseClients supabase, FcmClient fcm, JobsProperties props, Inbox inbox) {
        this.supabase = supabase;
        this.fcm = fcm;
        this.props = props;
        this.inbox = inbox;
    }

    /**
     * Constant-time check of the scheduler's shared secret.
     *
     * Returns false when the secret is unset: an unconfigured secret must fail
     * closed, or deploying without one leaves an open endpoint that writes rows
     * and sends push notifications.
     */
    public static boolean cronAuthorised(String header, String secret) {
        if (secret == null || secret.isEmpty()) return false;
        if (header == null || header.isEmpty()) return false;
        return MessageDigest.isEqual(header.getBytes(StandardCharsets.UTF_8), secret.getBytes(StandardCharsets.UTF_8));
    }

    public boolean cronAuthorised(String header) {
        return cronAuthorised(header, props.cronSecret());
    }

    /** The notification text. Vietnamese, and short enough to read on a lock screen. */
    public static Text reminderText(DueReminder r) {
        String medicine = r.medicine() == null ? "thuốc" : r.medicine();
        // "20:00:00" -> "20:00". Postgres sends seconds; nobody needs them.
        String time = r.dueTime().length() > 5 ? r.dueTime().substring(0, 5) : r.dueTime();
        return new Text("Đến giờ uống " + medicine, r.dosage() == null ? time : r.dosage() + " · " + time);
    }

    /**
     * Turns due {@code medication_schedules} into push notifications.
     *
     * {@code claim_due_reminders()} logs and returns each dose exactly once, so
     * calling this twice in a row is safe and the second call sends nothing.
     * Overlapping runs are likewise harmless; a <em>gap</em> longer than the
     * window is not, which is why the window is generous.
     *
     * @throws com.dfoi.drfamilyoi.supabase.PostgrestException when the claim fails — the
     *         controller answers that with the database's own message, since the
     *         only caller is a scheduler holding the secret
     */
    public Outcome run() {
        List<DueReminder> due = supabase.asAdmin().post()
                .uri("/rest/v1/rpc/claim_due_reminders")
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("p_window_minutes", props.reminderWindowMinutes()))
                .retrieve().body(DUE);
        if (due == null) due = List.of();

        int sent = 0, dead = 0, failed = 0;
        // Sequential. A household-scale batch is a handful of sends, and serial
        // keeps one dead token from taking the others down with it. Parallelise
        // if a run ever takes long enough to notice.
        for (DueReminder reminder : due) {
            Text text = reminderText(reminder);
            Map<String, String> data = Map.of("log_id", reminder.logId(), "type", "MEDICATION_REMINDER");
            try {
                if (!pushAllowed(reminder.patientId())) { inbox.record(reminder.patientId(), null, text.title(), text.body(), data); continue; }
                boolean ok = fcm.send(new Notification(reminder.fcmToken(), text.title(), text.body(), data));
                if (ok) sent++; else dead++;
            } catch (RuntimeException e) {
                // The log row is already written, so the dose is not lost from
                // the patient's history — only the push failed. One bad send
                // must not cancel the rest of the batch.
                failed++;
                log.error("[jobs/reminders] send failed for log {}: {}", reminder.logId(), e.getMessage());
            }
        }
        return new Outcome(due.size(), sent, dead, failed);
    }

    /** DFOI-361 preference. Fails open: a missing 089 or a failed lookup must never silence a dose reminder. */
    private boolean pushAllowed(String patientId) {
        try {
            return !Boolean.FALSE.equals(supabase.asAdmin().post().uri("/rest/v1/rpc/push_allowed")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("p_user", patientId, "p_pref", "medication_reminders"))
                    .retrieve().body(Boolean.class));
        } catch (RuntimeException e) {
            log.warn("[jobs/reminders] push_allowed failed, sending anyway: {}", e.getMessage());
            return true;
        }
    }
}
