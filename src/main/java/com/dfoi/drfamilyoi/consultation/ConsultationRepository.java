package com.dfoi.drfamilyoi.consultation;

import tools.jackson.databind.JsonNode;
import java.util.Map;
import java.util.UUID;

/** Narrow server-only RPC port. Actor always comes from a verified JWT, never a request body. */
public interface ConsultationRepository {
    JsonNode call(String operation, UUID actor, Map<String, Object> arguments);
}
