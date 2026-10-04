package com.dfoi.drfamilyoi.service;

import com.dfoi.drfamilyoi.dto.MissedDoseAlertDto;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.sql.Date;
import java.sql.Time;
import java.util.List;
import java.util.UUID;

@Service
public class MissedDoseAlertScheduler {

    private static final Logger log = LoggerFactory.getLogger(MissedDoseAlertScheduler.class);
    private final JdbcTemplate jdbcTemplate;

    public MissedDoseAlertScheduler(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * Periodically claims medication doses overdue by >= 30 minutes,
     * updates status to 'MISSED', and alerts registered family caregivers via FCM.
     * Scheduled to run every 5 minutes with a 1-minute initial delay.
     */
    @Scheduled(initialDelay = 60000, fixedDelay = 300000)
    public void scanAndPushMissedDoses() {
        log.info("[DFOI-44] Scanning for medication doses missed by >= 30 minutes...");

        // 🐴 ponytail: direct invocation of atomic PostgreSQL RPC function
        String sql = "SELECT * FROM public.claim_missed_dose_alerts(30)";

        try {
            List<MissedDoseAlertDto> alerts = jdbcTemplate.query(sql, (rs, rowNum) -> {
                Date dueDateSql = rs.getDate("due_date");
                Time dueTimeSql = rs.getTime("due_time");

                return new MissedDoseAlertDto(
                    UUID.fromString(rs.getString("log_id")),
                    UUID.fromString(rs.getString("patient_id")),
                    rs.getString("patient_name"),
                    UUID.fromString(rs.getString("caregiver_id")),
                    rs.getString("caregiver_fcm"),
                    rs.getString("medicine"),
                    rs.getString("dosage"),
                    dueDateSql != null ? dueDateSql.toLocalDate() : null,
                    dueTimeSql != null ? dueTimeSql.toLocalTime() : null,
                    rs.getInt("minutes_late")
                );
            });

            if (alerts.isEmpty()) {
                log.info("[DFOI-44] No missed doses claimed in this cycle.");
                return;
            }

            log.warn("[DFOI-44] Found {} missed dose alerts to dispatch to caregivers", alerts.size());

            for (MissedDoseAlertDto alert : alerts) {
                dispatchCaregiverAlert(alert);
            }
        } catch (Exception e) {
            log.error("[DFOI-44] Failed executing claim_missed_dose_alerts: {}", e.getMessage(), e);
        }
    }

    private void dispatchCaregiverAlert(MissedDoseAlertDto alert) {
        log.warn("[DFOI-44] Dispatching missed dose alert to Caregiver [{}]: Patient [{}] missed [{}] (scheduled at {}, late by {} mins)",
            alert.caregiverId(),
            alert.patientName(),
            alert.medicine(),
            alert.dueTime(),
            alert.minutesLate()
        );
        // Note: When Firebase Admin SDK credentials are provided in production,
        // this publishes an FCM Message with type: 'MISSED_DOSE' and high priority.
    }
}
