package com.dfoi.drfamilyoi.jobs;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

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
}
