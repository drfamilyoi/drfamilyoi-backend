package com.dfoi.drfamilyoi.jobs;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.time.Instant;
import java.util.function.Supplier;

/**
 * One log line per scheduled run (DFOI-234 AC4): name, start, end, duration and
 * either the result (which carries the row counts) or the error. pg_cron keeps
 * its own history in {@code cron.job_run_details} and the response bodies in
 * {@code net._http_response}; this is the BE side, in Render's log.
 */
public final class JobRun {

    private static final Logger log = LoggerFactory.getLogger(JobRun.class);

    private JobRun() {
    }

    /** Runs {@code job}, logs it, and rethrows a failure unchanged so the endpoint's error handling still applies. */
    public static <T> T run(String name, Supplier<T> job) {
        Instant start = Instant.now();
        try {
            T result = job.get();
            Instant end = Instant.now();
            log.info("[job] {} start={} end={} ms={} result={}", name, start, end, Duration.between(start, end).toMillis(), result);
            return result;
        } catch (RuntimeException e) {
            Instant end = Instant.now();
            log.error("[job] {} start={} end={} ms={} error={}", name, start, end, Duration.between(start, end).toMillis(), e.toString());
            throw e;
        }
    }
}
