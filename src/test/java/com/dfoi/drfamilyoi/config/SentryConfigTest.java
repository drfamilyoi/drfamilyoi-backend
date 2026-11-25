package com.dfoi.drfamilyoi.config;

import io.sentry.SentryEvent;
import io.sentry.protocol.Request;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class SentryConfigTest {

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
