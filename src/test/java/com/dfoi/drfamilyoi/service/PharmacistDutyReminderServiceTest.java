package com.dfoi.drfamilyoi.service;

import com.dfoi.drfamilyoi.consultation.ConsultationRpc;
import com.dfoi.drfamilyoi.jobs.FcmClient;
import com.dfoi.drfamilyoi.jobs.Notification;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class PharmacistDutyReminderServiceTest {
    @Test
    void sendsOnlyTheClaimedDeviceAndSkipsAnExpiredReminder() {
        ConsultationRpc rpc = mock(ConsultationRpc.class);
        FcmClient fcm = mock(FcmClient.class);
        Instant expires = Instant.now().plusSeconds(240);
        var rows = JsonMapper.builder().build().readTree("""
                [{"recipientId":"ph","token":"shift-device","expiresAt":"%s"},
                 {"recipientId":"old","token":"expired","expiresAt":"2020-01-01T00:00:00Z"}]
                """.formatted(expires));
        when(rpc.call("claim_pharmacist_duty_reminders", Map.of())).thenReturn(rows);
        when(fcm.send(any(Notification.class), eq(false))).thenReturn(true);

        assertEquals(1, new PharmacistDutyReminderService(rpc, fcm).run());
        ArgumentCaptor<Notification> sent = ArgumentCaptor.forClass(Notification.class);
        verify(fcm).send(sent.capture(), eq(false));
        assertEquals("shift-device", sent.getValue().token());
        assertEquals(expires, sent.getValue().expiresAt());
        assertEquals("ph", sent.getValue().data().get("recipientId"));
    }

    private static tools.jackson.databind.JsonNode rows(String json) {
        return JsonMapper.builder().build().readTree(json);
    }

    @Test
    void noClaimedRemindersSendsNothing() {
        ConsultationRpc rpc = mock(ConsultationRpc.class);
        FcmClient fcm = mock(FcmClient.class);
        when(rpc.call("claim_pharmacist_duty_reminders", Map.of())).thenReturn(rows("[]"));
        assertEquals(0, new PharmacistDutyReminderService(rpc, fcm).run());
        verifyNoInteractions(fcm);
    }

    @Test
    void aRefusedPushIsNotCounted() {
        ConsultationRpc rpc = mock(ConsultationRpc.class);
        FcmClient fcm = mock(FcmClient.class);
        when(rpc.call("claim_pharmacist_duty_reminders", Map.of())).thenReturn(rows(
                "[{\"recipientId\":\"ph\",\"token\":\"t\",\"expiresAt\":\"%s\"}]".formatted(Instant.now().plusSeconds(240))));
        when(fcm.send(any(Notification.class), eq(false))).thenReturn(false);
        assertEquals(0, new PharmacistDutyReminderService(rpc, fcm).run());
    }

    @Test
    void aMalformedRowDoesNotStopTheOthers() {
        ConsultationRpc rpc = mock(ConsultationRpc.class);
        FcmClient fcm = mock(FcmClient.class);
        when(rpc.call("claim_pharmacist_duty_reminders", Map.of())).thenReturn(rows(
                "[{\"recipientId\":\"bad\",\"token\":\"x\",\"expiresAt\":\"not-a-date\"},"
              + "{\"recipientId\":\"ok\",\"token\":\"y\",\"expiresAt\":\"%s\"}]".formatted(Instant.now().plusSeconds(240))));
        when(fcm.send(any(Notification.class), eq(false))).thenReturn(true);
        assertEquals(1, new PharmacistDutyReminderService(rpc, fcm).run());
    }

    @Test
    void aReminderThatExpiresRightNowIsSkipped() {
        ConsultationRpc rpc = mock(ConsultationRpc.class);
        FcmClient fcm = mock(FcmClient.class);
        when(rpc.call("claim_pharmacist_duty_reminders", Map.of())).thenReturn(rows(
                "[{\"recipientId\":\"ph\",\"token\":\"t\",\"expiresAt\":\"%s\"}]".formatted(Instant.now())));
        assertEquals(0, new PharmacistDutyReminderService(rpc, fcm).run());
        verify(fcm, never()).send(any(Notification.class), eq(false));
    }
}
