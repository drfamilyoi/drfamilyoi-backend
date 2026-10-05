package com.dfoi.drfamilyoi.ai;

import com.dfoi.drfamilyoi.dto.response.AiReply;
import com.dfoi.drfamilyoi.dto.response.ScheduleDraft;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

/** DFOI-46: a schedule draft reaches the app only in a shape S19 can open. */
class ScheduleVerifierTest {

    static final ObjectMapper JSON = JsonMapper.builder().build();
    static final CurrentPlan METFORMIN = new CurrentPlan("p-1", "Metformin 500mg", "1 viên (Viên nén)",
            "Bữa ăn: Sau ăn", List.of("08:00", "20:00"));
    static final AiReply REPLY = new AiReply("Mình đã soạn sẵn lịch, bạn mở form để kiểm tra rồi bấm lưu nhé.",
            "NONE", List.of(), List.of(), List.of(), List.of("answer risk=NONE"));

    static AiReply attach(String draft) {
        return ScheduleVerifier.attach(REPLY, JSON.readTree(draft), List.of(METFORMIN));
    }

    @Test
    void aCreateKeepsWhatS19AcceptsAndNormalisesTimes() {
        AiReply r = attach("""
                {"op": "create", "name": "Paracetamol 500mg", "form": "viên nén", "dosage_per_time": "1 viên",
                 "alarm_times": ["20:00", "8:00", "08:00"], "duration_days": 5, "meal_timing": "Sau ăn"}
                """);
        assertEquals(new ScheduleDraft("create", null, "Paracetamol 500mg", "Viên nén", "1 viên",
                List.of("08:00", "20:00"), 5, "Sau ăn"), r.schedule());
        assertEquals(REPLY.reply(), r.reply());
        assertEquals(List.of("answer risk=NONE", "schedule create Paracetamol 500mg 08:00, 20:00"), r.trace());
    }

    @Test
    void fieldsS19DoesNotOfferAreLeftForTheUserToFill() {
        AiReply r = attach("""
                {"op": "create", "name": "Paracetamol", "form": "Viên sủi", "dosage_per_time": "một ít",
                 "alarm_times": ["08:00"], "duration_days": 900, "meal_timing": "lúc đói"}
                """);
        assertEquals(new ScheduleDraft("create", null, "Paracetamol", null, null, List.of("08:00"), null, null),
                r.schedule());
    }

    @Test
    void anUpdateNamesAPlanTheUserHasAndTakesItsName() {
        AiReply r = attach("{\"op\": \"update\", \"plan_id\": \"p-1\", \"alarm_times\": [\"07:30\"]}");
        assertEquals(new ScheduleDraft("update", "p-1", "Metformin 500mg", null, null, List.of("07:30"), null, null),
                r.schedule());
    }

    @Test
    void aDeleteCarriesOnlyThePlanAndItsName() {
        AiReply r = attach("{\"op\": \"delete\", \"plan_id\": \"p-1\", \"alarm_times\": [\"07:30\"]}");
        assertEquals(new ScheduleDraft("delete", "p-1", "Metformin 500mg", null, null, null, null, null), r.schedule());
    }

    @Test
    void aDroppedDraftSaysSoAndLeavesTheReasonInTheTrace() {
        String[][] cases = {
                {"{\"op\": \"update\", \"plan_id\": \"p-999\", \"alarm_times\": [\"07:30\"]}", "schedule ✗ no plan \"p-999\""},
                {"{\"op\": \"create\", \"name\": \"Paracetamol\"}", "schedule ✗ no times"},
                {"{\"op\": \"create\", \"alarm_times\": [\"08:00\"]}", "schedule ✗ no name"},
                {"{\"op\": \"create\", \"name\": \"X\", \"alarm_times\": [\"8h sáng\"]}", "schedule ✗ time \"8h sáng\""},
                {"{\"op\": \"update\", \"plan_id\": \"p-1\"}", "schedule ✗ nothing to change"},
                {"{\"op\": \"create\", \"name\": \"X\", \"alarm_times\": [\"01:00\", \"02:00\", \"03:00\", \"04:00\", \"05:00\", \"06:00\", \"07:00\"]}",
                        "schedule ✗ over 6 times"},
                {"{\"op\": \"archive\", \"plan_id\": \"p-1\"}", "schedule ✗ op \"archive\""},
        };
        for (String[] c : cases) {
            AiReply r = attach(c[0]);
            assertNull(r.schedule(), c[0]);
            assertEquals(REPLY.reply() + "\n\n" + ScheduleVerifier.DROPPED, r.reply(), c[0]);
            assertEquals(c[1], r.trace().get(r.trace().size() - 1), c[0]);
        }
    }

    @Test
    void noDraftLeavesTheReplyAlone() {
        assertSame(REPLY, ScheduleVerifier.attach(REPLY, null, List.of(METFORMIN)));
    }

    @Test
    void aPlanRowReadsItsTimesAndPrefersTheRegisteredName() {
        JsonNode row = JSON.readTree("""
                {"id": "p-2", "custom_medicine_name": "augmentin", "dosage": "1 viên (Viên nén)",
                 "instructions": "Bữa ăn: Sau ăn", "commercial_drugs": {"ten_thuoc": "Augmentin 625mg"},
                 "medication_schedules": [{"reminder_time": "20:00:00"}, {"reminder_time": "08:00:00"}]}
                """);
        assertEquals(new CurrentPlan("p-2", "Augmentin 625mg", "1 viên (Viên nén)", "Bữa ăn: Sau ăn",
                List.of("08:00", "20:00")), CurrentPlan.from(row));
        assertNull(CurrentPlan.from(JSON.readTree("{\"id\": \"p-3\", \"custom_medicine_name\": \" \"}")));
    }
}
