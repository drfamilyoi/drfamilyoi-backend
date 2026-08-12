package com.dfoi.drfamilyoi.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.ColumnDefault;

import java.time.OffsetDateTime;
import java.util.UUID;

@Getter
@Setter
@Entity
@Table(name = "clinical_monographs", uniqueConstraints = {@UniqueConstraint(name = "clinical_monographs_active_ingredient_name_key",
        columnNames = {"active_ingredient_name"})})
public class ClinicalMonograph {
    @Id
    @ColumnDefault("uuid_generate_v4()")
    @Column(name = "id", nullable = false)
    private UUID id;

    @Column(name = "active_ingredient_name", nullable = false, length = Integer.MAX_VALUE)
    private String activeIngredientName;

    @Column(name = "pharmacological_class", length = Integer.MAX_VALUE)
    private String pharmacologicalClass;

    @Column(name = "indications", length = Integer.MAX_VALUE)
    private String indications;

    @Column(name = "contraindications", length = Integer.MAX_VALUE)
    private String contraindications;

    @Column(name = "side_effects", length = Integer.MAX_VALUE)
    private String sideEffects;

    @Column(name = "interactions", length = Integer.MAX_VALUE)
    private String interactions;

    @ColumnDefault("CURRENT_TIMESTAMP")
    @Column(name = "created_at")
    private OffsetDateTime createdAt;


}