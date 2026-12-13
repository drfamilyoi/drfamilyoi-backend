package com.dfoi.drfamilyoi.jobs;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Sentry is off in tests (no DSN): check-ins must not change what a job returns or throws. */
class JobRunTest {

    @Test
    void returnsTheResult() {
        assertEquals(3, JobRun.run("test", () -> 3));
    }

    @Test
    void rethrowsTheSameFailure() {
        IllegalStateException boom = new IllegalStateException("db down");
        assertSame(boom, assertThrows(IllegalStateException.class, () -> JobRun.run("test", () -> { throw boom; })));
    }

    @Test
    void returnsTheJobsResult() {
        assertEquals(3, JobRun.run("reminders", () -> 3));
    }

    @Test
    void rethrowsTheJobsFailureUnchanged() {
        IllegalStateException boom = new IllegalStateException("db down");
        assertSame(boom, assertThrows(IllegalStateException.class, () -> JobRun.run("payouts-run", () -> { throw boom; })));
    }

    @Test
    void everyMonitoredJobHasASchedule() {
        for (String name : JobRun.monitored()) assertNotNull(JobRun.SCHEDULES.get(name), name);
    }
}
