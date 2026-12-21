package com.dfoi.drfamilyoi.jobs;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * @param cronSecret            the whole authentication for {@code /jobs/**}. Unset means
 *                              the endpoint refuses every call — it fails closed on purpose.
 * @param reminderWindowMinutes how far back {@code claim_due_reminders} looks. A gap between
 *                              scheduler runs longer than this silently drops reminders.
 * @param fcmServiceAccountJson the whole Firebase service-account JSON, on one line.
 *                              A real secret; lives in Render's environment, never a file.
 */
@ConfigurationProperties(prefix = "jobs")
public record JobsProperties(
        String cronSecret,
        @DefaultValue("15") int reminderWindowMinutes,
        String fcmServiceAccountJson) {
}
