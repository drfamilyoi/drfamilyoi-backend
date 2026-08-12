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
@Table(name = "users", uniqueConstraints = {
        @UniqueConstraint(name = "users_email_key",
                columnNames = {"email"}),
        @UniqueConstraint(name = "users_phone_key",
                columnNames = {"phone"})})
public class User {
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    @Column(name = "id", nullable = false)
    private UUID id;

    @Column(name = "email", nullable = false, length = Integer.MAX_VALUE)
    private String email;

    @Column(name = "full_name", nullable = false, length = Integer.MAX_VALUE)
    private String fullName;

    @ColumnDefault("'PATIENT'")
    @Column(name = "role", length = Integer.MAX_VALUE)
    private String role;

    @Column(name = "fcm_token", length = Integer.MAX_VALUE)
    private String fcmToken;

    @Column(name = "avatar_url", length = Integer.MAX_VALUE)
    private String avatarUrl;

    @ColumnDefault("CURRENT_TIMESTAMP")
    @Column(name = "created_at")
    private OffsetDateTime createdAt;

    @ColumnDefault("CURRENT_TIMESTAMP")
    @Column(name = "updated_at")
    private OffsetDateTime updatedAt;

    @Column(name = "phone", length = Integer.MAX_VALUE)
    private String phone;

    @Column(name = "address", length = Integer.MAX_VALUE)
    private String address;

    @Column(name = "deleted_at")
    private OffsetDateTime deletedAt;

    @ColumnDefault("0.0")
    @Column(name = "rating_avg")
    private BigDecimal ratingAvg;

    @ColumnDefault("0")
    @Column(name = "rating_count")
    private Integer ratingCount;


}