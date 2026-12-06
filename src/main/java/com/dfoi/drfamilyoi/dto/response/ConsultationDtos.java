package com.dfoi.drfamilyoi.dto.response;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Explicit API DTOs; never serialize database rows or notification tokens. */
public final class ConsultationDtos {
    private ConsultationDtos() { }
    public enum Status { PENDING, ACTIVE, REJECTED, CANCELLED, EXPIRED, COMPLETED }
    /** DFOI-339: the price of one consultation with a pharmacist (086 {@code consultation_fees}); null = no price. */
    public record Fee(long feeVnd) { }
    public record Pharmacist(UUID id, String name, List<String> specialties, BigDecimal rating,
                             int ratingCount, boolean onDuty, Integer yearsExperience, Fee fee, String avatarUrl,
                             String pharmacyName, String pharmacyAddress) { }
    public record PublicReview(int rating, String feedback, Instant ratedAt) { }
    public record PublicPharmacistProfile(UUID id, String name, String avatarUrl, String bio,
            String workplace, List<String> specialties, List<String> languages, Integer yearsExperience,
            boolean onDuty, BigDecimal rating, long ratingCount, Map<String, Long> histogram,
            List<PublicReview> reviews, Integer nextOffset, Fee fee, String pharmacyName, String pharmacyAddress) { }
    public record Session(UUID id, UUID patientId, UUID pharmacistId, String patientName, String pharmacistName,
                          String topic, String requestNote, Status status, Instant createdAt, Instant acceptedAt,
                          Instant endedAt, UUID endedBy, UUID cancelledBy, Instant expiresAt,
                          String pharmacistAvatarUrl, String patientAvatarUrl, Boolean videoAllowed, Boolean autoVoice,
                          UUID prescriptionPurchaseId) { }
    public record Directory(List<Pharmacist> items, UUID nextAfterId, Instant serverNow) { }
    public record RankedDirectory(List<Pharmacist> items, String nextCursor, String snapshotCursor,
                                  Instant expiresAt, Instant serverNow) { }
    public record Sessions(List<Session> items, UUID nextAfterId, Instant serverNow) { }
    public record Detail(Session session, Instant serverNow) { }
    public record PendingRequest(UUID id, UUID patientId, String patientName, String topic, String requestNote,
                                 Instant createdAt, Instant expiresAt, long waitingSeconds, String patientAvatarUrl) { }
    public record PendingCursor(Instant createdAt, UUID id) { }
    public record PendingInbox(List<PendingRequest> items, PendingCursor nextCursor, Instant serverNow) { }
}
