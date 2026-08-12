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
@Table(name = "medicine_knowledge_vectors")
public class MedicineKnowledgeVector {
    @Id
    @ColumnDefault("uuid_generate_v4()")
    @Column(name = "id", nullable = false)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "monograph_id")
    private ClinicalMonograph monograph;

    @Column(name = "section_name", length = Integer.MAX_VALUE)
    private String sectionName;

    @Column(name = "chunk_text", nullable = false, length = Integer.MAX_VALUE)
    private String chunkText;

    @Column(name = "embedding", columnDefinition = "vector(384)")
    private Object embedding;

    @ColumnDefault("CURRENT_TIMESTAMP")
    @Column(name = "created_at")
    private OffsetDateTime createdAt;


}