package com.dfoi.drfamilyoi.config;

import io.sentry.SentryEvent;
import io.sentry.SentryOptions;
import io.sentry.protocol.Request;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class SentryConfigTest {

    @Test
    void productionDefaultsSampleRateToZeroPointTwoUnlessOverridden() {
        SentryOptions prod = new SentryOptions();
        prod.setEnvironment("production");
        SentryConfig.applyEnvironmentDefaults(prod, null);
        assertEquals(0.2, prod.getTracesSampleRate());

        SentryOptions local = new SentryOptions();
        local.setEnvironment("local");
        SentryConfig.applyEnvironmentDefaults(local, "");
        assertEquals(1.0, local.getTracesSampleRate());

        SentryOptions dev = new SentryOptions();
        dev.setEnvironment("dev");
        SentryConfig.applyEnvironmentDefaults(dev, null);
        assertEquals(1.0, dev.getTracesSampleRate());

        SentryOptions overridden = new SentryOptions();
        overridden.setEnvironment("production");
        overridden.setTracesSampleRate(0.5);
        SentryConfig.applyEnvironmentDefaults(overridden, "0.5");
        assertEquals(0.5, overridden.getTracesSampleRate());
    }

    @Test
    void anEventKeepsMethodAndPathButNoBodyHeaderQueryOrCookie() {
        SentryEvent e = new SentryEvent();
        Request r = new Request();
        r.setMethod("POST");
        r.setUrl("https://drfamilyoi-backend.onrender.com/api/v1/health-records");
        r.setQueryString("phone=0900000101");
        r.setData(Map.of("medicalData", "Tiểu đường"));
        r.setHeaders(Map.of("Authorization", "Bearer eyJ...", "Content-Type", "application/json"));
        r.setCookies("sb=1");
        e.setRequest(r);

        SentryEvent out = SentryConfig.scrub(e);

        assertEquals("POST", out.getRequest().getMethod());
        assertEquals("https://drfamilyoi-backend.onrender.com/api/v1/health-records", out.getRequest().getUrl());
        assertNull(out.getRequest().getQueryString());
        assertNull(out.getRequest().getData());
        assertNull(out.getRequest().getHeaders());
        assertNull(out.getRequest().getCookies());
    }

    @Test
    void anEventWithoutARequestPassesThrough() {
        SentryEvent e = new SentryEvent();
        assertSame(e, SentryConfig.scrub(e));
    }
}
