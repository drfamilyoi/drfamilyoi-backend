package com.dfoi.drfamilyoi.dto.response;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class ConsultationChatDtos {
    private ConsultationChatDtos() { }
    // Decimal strings preserve bigint precision in every client, including JavaScript.
    public record Message(UUID id, UUID sessionId, UUID senderId, String messageType,
                          String content, String sequence, Instant createdAt) { }
    public record Sent(Message message, boolean duplicate, ConsultationDtos.Session session, Instant serverNow) { }
    public record History(List<Message> items, String nextAfter, boolean hasMore, String highWater,
                          ConsultationDtos.Session session, Instant serverNow) { }
}
