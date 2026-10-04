package com.dfoi.drfamilyoi.dto;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.UUID;

public record MissedDoseAlertDto(
    UUID logId,
    UUID patientId,
    String patientName,
    UUID caregiverId,
    String caregiverFcm,
    String medicine,
    String dosage,
    LocalDate dueDate,
    LocalTime dueTime,
    int minutesLate
) {}
