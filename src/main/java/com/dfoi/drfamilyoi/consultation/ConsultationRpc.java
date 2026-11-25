package com.dfoi.drfamilyoi.consultation;

import com.dfoi.drfamilyoi.exception.HttpError;
import com.dfoi.drfamilyoi.supabase.PostgrestException;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The service_role-only functions of migration 065 (chat, end, rating, notes, reviews, complaints).
 * Each one is handed the caller ({@code p_actor} = the verified JWT subject) and checks it inside
 * one transaction, like 060/062. A refusal is a message starting with {@code invalid:},
 * {@code forbidden:}, {@code not found:} or {@code conflict:} — answered here as 400/403/404/409
 * with the rest of the message, which is safe to show.
 */
@Component
public class ConsultationRpc {

    public static final Pattern UUID_TEXT =
            Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

    private final SupabaseClients supabase;

    public ConsultationRpc(SupabaseClients supabase) {
        this.supabase = supabase;
    }

    public JsonNode call(String function, Map<String, Object> args) {
        try {
            return supabase.asAdmin().post().uri("/rest/v1/rpc/" + function)
                    .contentType(MediaType.APPLICATION_JSON).body(args)
                    .retrieve().body(JsonNode.class);
        } catch (PostgrestException e) {
            throw refusal(e);
        }
    }

    /** {@code "p_actor", actor, "p_session", id, …} — a map that, unlike {@code Map.of}, keeps nulls. */
    public static Map<String, Object> args(Object... pairs) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) out.put((String) pairs[i], pairs[i + 1]);
        return out;
    }

    public static String uuid(String value, String what) {
        if (value == null || !UUID_TEXT.matcher(value).matches()) throw HttpError.badRequest("invalid " + what);
        return value;
    }

    public static Long optionalPriceVersion(Object value) {
        if (value == null) return null;
        if ((value instanceof Integer || value instanceof Long) && ((Number) value).longValue() > 0) {
            return ((Number) value).longValue();
        }
        throw HttpError.badRequest("invalid priceVersion");
    }

    static RuntimeException refusal(PostgrestException e) {
        // Only a plpgsql RAISE EXCEPTION (P0001) is a deliberate refusal; any other
        // database error stays a PostgrestException (502) whatever its message says.
        if (!"P0001".equals(e.getCode())) return e;
        String message = String.valueOf(e.getMessage());
        int colon = message.indexOf(':');
        HttpStatus status = switch (colon < 0 ? "" : message.substring(0, colon)) {
            case "invalid" -> HttpStatus.BAD_REQUEST;
            case "forbidden" -> HttpStatus.FORBIDDEN;
            case "not found" -> HttpStatus.NOT_FOUND;
            case "conflict" -> HttpStatus.CONFLICT;
            default -> null;
        };
        return status == null ? e : new HttpError(status, message.substring(colon + 1).strip());
    }
}
