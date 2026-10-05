package com.dfoi.drfamilyoi.ai;

import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * One active {@code medication_plans} row with its reminder times: what the
 * prompt lists as "thuốc đang dùng" and what a schedule draft may update or
 * delete. S19 writes {@code dosage} as "1 viên (Viên nén)" and
 * {@code instructions} as "Bữa ăn: Sau ăn".
 */
public record CurrentPlan(String id, String name, String dosage, String instructions, List<String> times) {

    /** The columns {@link #from} reads, as a PostgREST {@code select}. */
    public static final String SELECT =
            "id,custom_medicine_name,dosage,instructions,commercial_drugs(ten_thuoc),medication_schedules(reminder_time)";

    /** One row of {@link #SELECT}; null when it has no name to show. */
    public static CurrentPlan from(JsonNode row) {
        String name = row.path("commercial_drugs").path("ten_thuoc").asString("");
        if (name.isBlank()) name = row.path("custom_medicine_name").asString("");
        if (name.isBlank()) return null;
        List<String> times = new ArrayList<>();
        for (JsonNode s : row.path("medication_schedules")) {
            String t = s.path("reminder_time").asString("");
            if (t.length() >= 5) times.add(t.substring(0, 5));   // "08:00:00" → "08:00"
        }
        Collections.sort(times);
        return new CurrentPlan(row.path("id").asString(""), name.trim(), row.path("dosage").asString("").trim(),
                row.path("instructions").asString("").trim(), List.copyOf(times));
    }

    /** {@code - Augmentin · 1 viên (Viên nén) · 08:00, 20:00 · Bữa ăn: Sau ăn (mã lịch: p-1)} */
    String promptLine() {
        List<String> parts = new ArrayList<>(List.of(name));
        if (!dosage.isEmpty()) parts.add(dosage);
        if (!times.isEmpty()) parts.add(String.join(", ", times));
        if (!instructions.isEmpty()) parts.add(instructions);
        return "- " + String.join(" · ", parts) + " (mã lịch: " + id + ")";
    }
}
