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
@Table(name = "wallets", uniqueConstraints = {@UniqueConstraint(name = "wallets_pharmacist_id_key",
        columnNames = {"pharmacist_id"})})
public class Wallet {
    @Id
    @ColumnDefault("uuid_generate_v4()")
    @Column(name = "id", nullable = false)
    private UUID id;

    @OneToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "pharmacist_id")
    private User pharmacist;

    @ColumnDefault("0.00")
    @Column(name = "balance")
    private BigDecimal balance;

    @ColumnDefault("0.00")
    @Column(name = "total_earned")
    private BigDecimal totalEarned;

    @ColumnDefault("CURRENT_TIMESTAMP")
    @Column(name = "updated_at")
    private OffsetDateTime updatedAt;

    @ColumnDefault("CURRENT_TIMESTAMP")
    @Column(name = "created_at")
    private OffsetDateTime createdAt;

    @ColumnDefault("0")
    @Column(name = "version")
    private Long version;


}