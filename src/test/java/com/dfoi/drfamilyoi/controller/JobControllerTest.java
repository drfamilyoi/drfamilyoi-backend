package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.service.ApplicationPrecheckService;
import com.dfoi.drfamilyoi.config.SecurityConfig;
import com.dfoi.drfamilyoi.jobs.DoseTakenJob;
import com.dfoi.drfamilyoi.jobs.MissedDoseJob;
import com.dfoi.drfamilyoi.jobs.ReminderJob;
import com.dfoi.drfamilyoi.supabase.PostgrestException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The HTTP edge of the cron endpoint: header auth, no bearer token, loud 502. */
@WebMvcTest(JobController.class)
@Import(SecurityConfig.class)
@TestPropertySource(properties = {
        "supabase.url=https://example.supabase.co",
        "supabase.publishable-key=sb_publishable_test",
})
class JobControllerTest {

    @Autowired
    MockMvc mvc;

    @MockitoBean
    JwtDecoder jwtDecoder;
    @MockitoBean
    ReminderJob job;
    @MockitoBean
    MissedDoseJob missed;
    @MockitoBean
    DoseTakenJob taken;
    @MockitoBean
    ApplicationPrecheckService prechecks;

    @Test
    void applicationPrechecksNeedTheSecretAndReportTheOutcome() throws Exception {
        when(job.cronAuthorised(null)).thenReturn(false);
        mvc.perform(post("/jobs/application-prechecks")).andExpect(status().isUnauthorized());
        verify(prechecks, never()).runDue();

        when(job.cronAuthorised("s3cret")).thenReturn(true);
        when(prechecks.runDue()).thenReturn(new ApplicationPrecheckService.Outcome(2, 1, 1, 0, 0, 0));
        mvc.perform(post("/jobs/application-prechecks").header("X-Cron-Secret", "s3cret"))
                .andExpect(status().isOk())
                .andExpect(content().json("{\"claimed\":2,\"passed\":1,\"needsReview\":1,\"failed\":0,\"lost\":0,\"errors\":0}"));
    }

    @Test
    void doseTakenNeedsTheSecretAndReportsTheOutcome() throws Exception {
        when(job.cronAuthorised(null)).thenReturn(false);
        mvc.perform(post("/jobs/dose-taken")).andExpect(status().isUnauthorized());
        verify(taken, never()).run();

        when(job.cronAuthorised("s3cret")).thenReturn(true);
        when(taken.run()).thenReturn(new DoseTakenJob.Outcome(3, 1, 2, 0, 0));
        mvc.perform(post("/jobs/dose-taken").header("X-Cron-Secret", "s3cret"))
                .andExpect(status().isOk())
                .andExpect(content().json("{\"claimed\":3,\"pushed\":1,\"inboxOnly\":2,\"dead\":0,\"failed\":0}"));
    }

    @Test
    void refusesWithoutTheSecretAndNeverRuns() throws Exception {
        when(job.cronAuthorised(null)).thenReturn(false);
        mvc.perform(post("/jobs/reminders"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().json("{\"error\":\"unauthorised\"}"));
        verify(job, never()).run();
    }

    @Test
    void refusesAWrongSecret() throws Exception {
        when(job.cronAuthorised("nope")).thenReturn(false);
        mvc.perform(post("/jobs/reminders").header("X-Cron-Secret", "nope"))
                .andExpect(status().isUnauthorized());
        verify(job, never()).run();
    }

    @Test
    void runsWithTheSecretAndNoBearerToken() throws Exception {
        when(job.cronAuthorised("s3cret")).thenReturn(true);
        when(job.run()).thenReturn(new ReminderJob.Outcome(3, 2, 1, 0));
        mvc.perform(post("/jobs/reminders").header("X-Cron-Secret", "s3cret"))
                .andExpect(status().isOk())
                .andExpect(content().json("{\"claimed\":3,\"sent\":2,\"dead\":1,\"failed\":0}"));
    }

    @Test
    void aFailedClaimReturnsTheDatabaseError() throws Exception {
        when(job.cronAuthorised(anyString())).thenReturn(true);
        when(job.run()).thenThrow(new PostgrestException(HttpStatus.NOT_FOUND, "PGRST202",
                "Could not find the function public.claim_due_reminders"));
        mvc.perform(post("/jobs/reminders").header("X-Cron-Secret", "s3cret"))
                .andExpect(status().isBadGateway())
                .andExpect(content().json("{\"error\":\"could not claim reminders\","
                        + "\"db\":{\"code\":\"PGRST202\",\"message\":\"Could not find the function public.claim_due_reminders\"}}"));
    }

    @Test
    void missedDosesRefusesWithoutTheSecret() throws Exception {
        when(job.cronAuthorised(null)).thenReturn(false);
        mvc.perform(post("/jobs/missed-doses")).andExpect(status().isUnauthorized());
        verify(missed, never()).run();
    }

    @Test
    void missedDosesRunsWithTheSecret() throws Exception {
        when(job.cronAuthorised("s3cret")).thenReturn(true);
        when(missed.run()).thenReturn(new MissedDoseJob.Outcome(2, 1, 1, 0));
        mvc.perform(post("/jobs/missed-doses").header("X-Cron-Secret", "s3cret"))
                .andExpect(status().isOk())
                .andExpect(content().json("{\"claimed\":2,\"sent\":1,\"dead\":1,\"failed\":0}"));
    }

    @Test
    void missedDosesFailedClaimIs502() throws Exception {
        when(job.cronAuthorised(anyString())).thenReturn(true);
        when(missed.run()).thenThrow(new PostgrestException(HttpStatus.NOT_FOUND, "PGRST202", "no function"));
        mvc.perform(post("/jobs/missed-doses").header("X-Cron-Secret", "s3cret"))
                .andExpect(status().isBadGateway())
                .andExpect(content().json("{\"error\":\"could not claim missed doses\","
                        + "\"db\":{\"code\":\"PGRST202\",\"message\":\"no function\"}}"));
    }
}
