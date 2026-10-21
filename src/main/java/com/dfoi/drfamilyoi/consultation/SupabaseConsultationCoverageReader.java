package com.dfoi.drfamilyoi.consultation;

import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.*;
import java.util.regex.Pattern;

/** Narrow privileged reads: family subscriptions are not visible under the patient's RLS. */
@Component
public class SupabaseConsultationCoverageReader implements ConsultationCoverageReader {
    private static final int PAGE = 200;
    private static final int MAX_PAGES = 1000; // Exhaustion is unavailability, never a partial success.
    private static final Pattern RANGE = Pattern.compile("(\\d+)-(\\d+)/(\\d+)");
    private final SupabaseClients clients;
    public SupabaseConsultationCoverageReader(SupabaseClients clients) { this.clients = clients; }

    @Override public Snapshot read(UUID actor, Instant now) {
        var packages = new ArrayList<Package>();
        for (var row : rows("subscription_packages", "code,sort,includes_consultation", "code.asc", Map.of())) {
            var sort = row.get("sort"); var included = row.get("includes_consultation");
            require(sort != null && sort.isIntegralNumber() && sort.canConvertToInt()
                    && included != null && included.isBoolean());
            packages.add(new Package(text(row,"code"), sort.asInt(), included.asBoolean()));
        }
        var hosts = new TreeSet<UUID>();
        for (var row : rows("family_relationships", "caregiver_id", "caregiver_id.asc",
                Map.of("patient_id", "eq." + actor))) hosts.add(uuid(row,"caregiver_id"));
        var owners = new TreeSet<>(hosts); owners.add(actor);
        var periods = new ArrayList<Period>();
        for (var owner : owners) {
            var ids = new HashSet<UUID>();
            for (var row : rows("subscriptions", "id,user_id,package,starts_at,ends_at", "id.asc",
                    Map.of("user_id", "eq." + owner, "ends_at", "gt." + now))) {
                UUID id = uuid(row,"id"); UUID returnedOwner = uuid(row,"user_id");
                require(owner.equals(returnedOwner) && ids.add(id));
                Instant start = Instant.parse(text(row,"starts_at")), end = Instant.parse(text(row,"ends_at"));
                require(start.isBefore(end) && end.isAfter(now));
                periods.add(new Period(id, owner, text(row,"package"), start, end));
            }
        }
        return new Snapshot(List.copyOf(packages), List.copyOf(hosts), List.copyOf(periods));
    }

    private List<JsonNode> rows(String table, String select, String order, Map<String,String> filters) {
        var out = new ArrayList<JsonNode>();
        long total = -1;
        for (int page = 0; page < MAX_PAGES; page++) {
            int offset = out.size();
            var response = clients.asAdmin().get().uri(builder -> {
                builder.path("/rest/v1/" + table).queryParam("select",select).queryParam("order",order)
                        .queryParam("limit",PAGE).queryParam("offset",offset);
                filters.forEach(builder::queryParam);
                return builder.build();
            }).header("Prefer","count=exact").retrieve().toEntity(JsonNode.class);
            JsonNode body = response.getBody();
            String range = response.getHeaders().getFirst("Content-Range");
            require(body != null && body.isArray() && range != null);
            if (body.isEmpty()) {
                require(range.equals("*/0") && offset == 0);
                return out;
            }
            var match = RANGE.matcher(range);
            require(match.matches());
            long start = Long.parseLong(match.group(1)), end = Long.parseLong(match.group(2));
            long count = Long.parseLong(match.group(3));
            require(start == offset && end >= start && end - start + 1 == body.size()
                    && body.size() <= PAGE && end < count && (total == -1 || count == total));
            total = count;
            body.forEach(row -> { require(row.isObject()); out.add(row); });
            if (out.size() == total) return out;
        }
        throw new IllegalStateException("coverage read budget exceeded");
    }

    private static UUID uuid(JsonNode row, String key) {
        String value = text(row,key);
        require(ConsultationRpc.UUID_TEXT.matcher(value).matches());
        return UUID.fromString(value);
    }
    private static String text(JsonNode row, String key) {
        var value = row.get(key);
        require(value != null && value.isString() && !value.asString().isBlank());
        return value.asString();
    }
    private static void require(boolean valid) {
        if (!valid) throw new IllegalStateException("invalid coverage metadata");
    }
}
