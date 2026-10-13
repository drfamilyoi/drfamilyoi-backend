package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.jobs.JobsProperties;
import com.dfoi.drfamilyoi.service.ConsultationNotificationService;
import org.junit.jupiter.api.Test;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ConsultationJobControllerTest {
    @Test void missingConfigAndIncorrectSecretCannotReachDatabase() {
        var notifications = mock(ConsultationNotificationService.class);
        var unset = new ConsultationJobController(new JobsProperties("",15,""),notifications);
        assertEquals(401,unset.sweep("").getStatusCode().value());
        var configured = new ConsultationJobController(new JobsProperties("local-test-secret",15,""),notifications);
        assertEquals(401,configured.sweep(null).getStatusCode().value());
        assertEquals(401,configured.sweep("wrong").getStatusCode().value());
        verifyNoInteractions(notifications);
    }
    @Test void correctSecretInvokesExternalSweepHook() {
        var notifications = mock(ConsultationNotificationService.class);
        when(notifications.sweep()).thenReturn(Map.of("expired",2,"delivered",1));
        var controller = new ConsultationJobController(new JobsProperties("local-test-secret",15,""),notifications);
        assertEquals(200,controller.sweep("local-test-secret").getStatusCode().value());
        verify(notifications).sweep();
    }
}
