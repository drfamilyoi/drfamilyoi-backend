package com.dfoi.drfamilyoi.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.ColumnDefault;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.UUID;

@Getter
@Setter
@Entity
@Table(name = "medication_plans")
public class MedicationPlan {
    @Id
    @ColumnDefault("uuid_generate_v4()")
    @Column(name = "id", nullable = false)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "patient_id")
    private User patient;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "prescription_id")
    private Prescription prescription;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "commercial_drug_id")
    private CommercialDrug commercialDrug;

    @Column(name = "custom_medicine_name", length = Integer.MAX_VALUE)
    private String customMedicineName;

    @Column(name = "dosage", nullable = false, length = Integer.MAX_VALUE)
    private String dosage;

    @Column(name = "instructions", length = Integer.MAX_VALUE)
    private String instructions;

    @ColumnDefault("'DAILY'")
    @Column(name = "frequency_type", length = Integer.MAX_VALUE)
    private String frequencyType;

    @ColumnDefault("0")
    @Column(name = "stock_quantity")
    private Integer stockQuantity;

    @Column(name = "start_date", nullable = false)
    private LocalDate startDate;

    @Column(name = "end_date", nullable = false)
    private LocalDate endDate;

    @ColumnDefault("'ACTIVE'")
    @Column(name = "status", length = Integer.MAX_VALUE)
    private String status;

    @ColumnDefault("CURRENT_TIMESTAMP")
    @Column(name = "created_at")
    private OffsetDateTime createdAt;


}