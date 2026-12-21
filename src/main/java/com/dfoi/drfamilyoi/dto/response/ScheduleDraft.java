package com.dfoi.drfamilyoi.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

/**
 * A medication schedule the assistant drafted from the user's words (DFOI-46).
 * Nothing is saved: the app opens S19 with these fields — the same keys S19
 * reads from its route arguments — and the user saves it there. For create, an
 * absent field is left for the user (S19's default). For update, the app merges
 * the draft onto the plan's current values: an absent field keeps the plan's
 * value, and {@code alarm_times} is the full set of times after the edit — it
 * replaces the plan's times, never appends to them.
 *
 * @param op {@code create}, {@code update} or {@code delete}
 * @param id the plan to update or delete; absent for create
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ScheduleDraft(String op, String id, String name, String form,
                            @JsonProperty("dosage_per_time") String dosagePerTime,
                            @JsonProperty("alarm_times") List<String> alarmTimes,
                            @JsonProperty("duration_days") Integer durationDays,
                            @JsonProperty("meal_timing") String mealTiming) {
}
