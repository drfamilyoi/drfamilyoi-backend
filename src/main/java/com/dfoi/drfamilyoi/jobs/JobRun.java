package com.dfoi.drfamilyoi.jobs;

import io.sentry.MonitorConfig;
import io.sentry.MonitorSchedule;
import io.sentry.util.CheckInUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import static java.util.Map.entry;

/**
 * One log line per scheduled run (DFOI-234 AC4): name, start, end, duration and either the result (which carries
 * the row counts) or the error. pg_cron keeps its own history in {@code cron.job_run_details}; this is the BE side.
 * DFOI-451 AC4: the jobs in SENTRY_CRON_MONITORS also check in to Sentry, so a failed or missing run alerts.
 */
public final class JobRun {

    private static final Logger log = LoggerFactory.getLogger(JobRun.class);

    /** pg_cron schedules (UTC), from {@code select jobname, schedule from cron.job} on 25/11/2026. Keep in sync. */
    static final Map<String, String> SCHEDULES = Map.ofEntries(
            entry("application-prechecks", "* * * * *"), entry("bookings-due", "* * * * *"),
            entry("bookings-expiry", "*/5 * * * *"), entry("consultation-expiry", "*/5 * * * *"),
            entry("dose-taken", "* * * * *"), entry("missed-doses", "*/5 * * * *"),
            entry("orders-routing", "* * * * *"), entry("payments-reconcile", "*/5 * * * *"),
            entry("payments-refunds", "*/5 * * * *"), entry("payouts-run", "0 2 * * *"),
            entry("plan-calls", "* * * * *"), entry("reminders", "*/10 * * * *"),
            entry("subscriptions-expiry", "*/5 * * * *"));

    // ponytail: env read once; Sentry's free plan caps monitors, so only the AC4 three by default.
    private static final Set<String> MONITORED = Arrays.stream(
                    System.getenv().getOrDefault("SENTRY_CRON_MONITORS", "payouts-run,reminders,plan-calls").split(","))
            .map(String::trim).filter(SCHEDULES::containsKey).collect(Collectors.toUnmodifiableSet());

    private JobRun() {
    }

    static Set<String> monitored() {
        return MONITORED;
    }

    /** Runs {@code job}, logs it, and rethrows a failure unchanged so the endpoint's error handling still applies. */
    public static <T> T run(String name, Supplier<T> job) {
        Instant start = Instant.now();
        try {
            T result = MONITORED.contains(name) ? checkedIn(name, job) : job.get();
            Instant end = Instant.now();
            log.info("[job] {} start={} end={} ms={} result={}", name, start, end, Duration.between(start, end).toMillis(), result);
            return result;
        } catch (RuntimeException e) {
            Instant end = Instant.now();
            log.error("[job] {} start={} end={} ms={} error={}", name, start, end, Duration.between(start, end).toMillis(), e.toString());
            throw e;
        }
    }

    private static <T> T checkedIn(String name, Supplier<T> job) {
        MonitorConfig config = new MonitorConfig(MonitorSchedule.crontab(SCHEDULES.get(name)));
        config.setTimezone("UTC");
        config.setCheckinMargin(5L); // Render free can take ~30 s to wake; pg_cron itself is punctual
        config.setMaxRuntime(5L);
        try {
            return CheckInUtils.withCheckIn(name, config, job::get);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e); // a Supplier cannot throw a checked exception; never reached
        }
    }
}
