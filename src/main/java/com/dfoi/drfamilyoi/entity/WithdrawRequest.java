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
@Table(name = "withdraw_requests")
public class WithdrawRequest {
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    @Column(name = "id", nullable = false)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "pharmacist_id")
    private User pharmacist;

    @Column(name = "amount", nullable = false)
    private BigDecimal amount;

    @Column(name = "bank_name", nullable = false, length = Integer.MAX_VALUE)
    private String bankName;

    @Column(name = "bank_account_number", nullable = false, length = Integer.MAX_VALUE)
    private String bankAccountNumber;

    @Column(name = "bank_account_name", nullable = false, length = Integer.MAX_VALUE)
    private String bankAccountName;

    @ColumnDefault("'PENDING'")
    @Column(name = "status", length = Integer.MAX_VALUE)
    private String status;

    @Column(name = "admin_notes", length = Integer.MAX_VALUE)
    private String adminNotes;

    @ColumnDefault("CURRENT_TIMESTAMP")
    @Column(name = "created_at")
    private OffsetDateTime createdAt;

    @Column(name = "processed_at")
    private OffsetDateTime processedAt;


}