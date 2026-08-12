package com.dfoi.drfamilyoi.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.ColumnDefault;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.UUID;

@Getter
@Setter
@Entity
@Table(name = "payments")
public class Payment {
    @Id
    @ColumnDefault("uuid_generate_v4()")
    @Column(name = "id", nullable = false)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "patient_id")
    private User patient;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "session_id")
    private ConsultationSession session;

    @Column(name = "amount", nullable = false)
    private BigDecimal amount;

    @ColumnDefault("'VND'")
    @Column(name = "currency", length = Integer.MAX_VALUE)
    private String currency;

    @Column(name = "payment_method", length = Integer.MAX_VALUE)
    private String paymentMethod;

    @Column(name = "transaction_id", length = Integer.MAX_VALUE)
    private String transactionId;

    @ColumnDefault("'PENDING'")
    @Column(name = "status", length = Integer.MAX_VALUE)
    private String status;

    @ColumnDefault("CURRENT_TIMESTAMP")
    @Column(name = "created_at")
    private OffsetDateTime createdAt;

    @Column(name = "paid_at")
    private OffsetDateTime paidAt;


}