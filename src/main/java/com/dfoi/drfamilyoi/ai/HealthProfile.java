package com.dfoi.drfamilyoi.ai;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * The slice of {@code health_profiles} the prompt needs. {@code medicalData} is
 * free-form jsonb (allergies, conditions, current drugs); its shape is not
 * settled, so it is carried as-is and handed to the model raw.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record HealthProfile(
        @JsonProperty("date_of_birth") String dateOfBirth,
        String gender,
        @JsonProperty("weight_kg") Number weightKg,
        @JsonProperty("height_cm") Number heightCm,
        @JsonProperty("medical_data") Object medicalData) {
}
