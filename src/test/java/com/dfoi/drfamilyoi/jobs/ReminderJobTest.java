package com.dfoi.drfamilyoi.jobs;

import org.junit.jupiter.api.Test;

import java.security.KeyPairGenerator;
import java.util.Base64;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The cron secret is the only authentication on an endpoint that writes rows
 * and sends push notifications, so it gets the same scrutiny as the JWT gate.
 * reminderText is here because it is what a patient actually reads.
 */
class ReminderJobTest {

    @Test
    void cronAuthorisedAcceptsOnlyTheExactSecret() {
        assertTrue(ReminderJob.cronAuthorised("s3cret", "s3cret"));
        assertFalse(ReminderJob.cronAuthorised("s3cret ", "s3cret"));
        assertFalse(ReminderJob.cronAuthorised("S3CRET", "s3cret"));
        assertFalse(ReminderJob.cronAuthorised("s3cre", "s3cret"));
    }

    @Test
    void cronAuthorisedFailsClosedWhenNoSecretIsConfigured() {
        // The regression that matters: deploying without CRON_SECRET must not
        // leave the endpoint open to anyone who omits the header.
        assertFalse(ReminderJob.cronAuthorised(null, null));
        assertFalse(ReminderJob.cronAuthorised("anything", null));
        assertFalse(ReminderJob.cronAuthorised("", ""));
    }

    @Test
    void cronAuthorisedRejectsAMissingHeader() {
        assertFalse(ReminderJob.cronAuthorised(null, "s3cret"));
        assertFalse(ReminderJob.cronAuthorised("", "s3cret"));
    }

    @Test
    void reminderTextDropsTheSecondsAndNamesTheMedicine() {
        var out = ReminderJob.reminderText(new ReminderJob.DueReminder("x", "y", "t", "Metformin 500mg", "1 viên", "20:00:00"));
        assertEquals("Đến giờ uống Metformin 500mg", out.title());
        assertEquals("1 viên · 20:00", out.body());
    }

    @Test
    void reminderTextSurvivesAPlanWithNoDrugNameOrDosage() {
        var out = ReminderJob.reminderText(new ReminderJob.DueReminder("x", "y", "t", null, null, "08:30:00"));
        assertEquals("Đến giờ uống thuốc", out.title());
        assertEquals("08:30", out.body());
    }

    @Test
    @SuppressWarnings("unchecked")
    void messageKeepsEveryDataValueAStringAndTargetsTheChannel() {
        Map<String, Object> message = (Map<String, Object>) new Notification(
                "t", "a", "b", Map.of("log_id", "abc", "type", "MEDICATION_REMINDER")).toMessage().get("message");
        for (var e : ((Map<String, Object>) message.get("data")).entrySet()) {
            assertInstanceOf(String.class, e.getValue(), e.getKey());
        }
        Map<String, Object> android = (Map<String, Object>) message.get("android");
        assertEquals("HIGH", android.get("priority"));
        assertEquals("medication_reminders", ((Map<String, Object>) android.get("notification")).get("channel_id"));
    }

    @Test
    void privateKeyParsesWithNewlinesFlattenedByAnEnvVar() throws Exception {
        // Env vars flatten the PEM's newlines into literal "\n"; the parser must put them back.
        var pair = KeyPairGenerator.getInstance("RSA").generateKeyPair();
        String pem = ("-----BEGIN PRIVATE KEY-----\n"
                + Base64.getMimeEncoder().encodeToString(pair.getPrivate().getEncoded())
                + "\n-----END PRIVATE KEY-----\n")
                .replace("\r\n", "\n")
                .replace("\n", "\\n"); // what a pasted key looks like after the env var ate the newlines
        assertNotNull(FcmClient.parsePkcs8(pem));
        assertEquals(pair.getPrivate(), FcmClient.parsePkcs8(pem));
    }
}
