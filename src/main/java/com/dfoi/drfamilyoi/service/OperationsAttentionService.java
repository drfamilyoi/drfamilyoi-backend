package com.dfoi.drfamilyoi.service;

import com.dfoi.drfamilyoi.exception.HttpError;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

import static com.dfoi.drfamilyoi.service.DashboardService.VN_ZONE;

@Service
public class OperationsAttentionService {
    private static final Logger log = LoggerFactory.getLogger(OperationsAttentionService.class);
    private static final int PREVIEW_SIZE = 4;
    private static final int PAGE_SIZE = 12;
    private static final int BATCH_SIZE = 250;
    private static final Duration WAIT_LIMIT = Duration.ofHours(48);
    private static final Set<String> GROUPS = Set.of("ALL", "PHARMACISTS", "REPORTS", "DRUGS");
    private static final ParameterizedTypeReference<List<Map<String, Object>>> ROWS =
            new ParameterizedTypeReference<>() {};

    private final SupabaseClients supabase;
    private final Clock clock;
    private final Executor executor;

    @Autowired
    public OperationsAttentionService(SupabaseClients supabase) {
        this(supabase, Clock.system(VN_ZONE), Executors.newVirtualThreadPerTaskExecutor());
    }

    OperationsAttentionService(SupabaseClients supabase, Clock clock, Executor executor) {
        this.supabase = supabase;
        this.clock = clock;
        this.executor = executor;
    }

    public record Task(String id, String targetId, String kind, String label, String date, boolean overdue) {}
    private record Source(String group, String kind, String table, String select, String labelColumn,
                          String dateColumn, boolean expiry, Map<String, String> filters) {}
    private record SourceResult(Long count, List<Task> tasks) {}

    public Map<String, Object> getAttention(String group, Integer page) {
        if (!GROUPS.contains(group) || (page != null && (page < 1 || page > Integer.MAX_VALUE / PAGE_SIZE))) {
            throw HttpError.badRequest("Bộ lọc hoặc trang công việc không hợp lệ");
        }
        Instant asOf = clock.instant();
        LocalDate today = asOf.atZone(VN_ZONE).toLocalDate();
        List<Source> sources = List.of(
                new Source("PHARMACISTS", "APPLICATION", "pharmacist_applications", "id,licence_number,created_at",
                        "licence_number", "created_at", false, Map.of("status", "eq.PENDING")),
                new Source("PHARMACISTS", "CREDENTIAL", "pharmacist_credentials", "id,user_id,title,expires_on",
                        "title", "expires_on", true, Map.of("kind", "neq.CCHN", "expires_on", "lt." + today)),
                new Source("REPORTS", "REPORT", "reports", "id,reference,created_at",
                        "reference", "created_at", false, Map.of("status", "in.(OPEN,IN_PROGRESS)")),
                new Source("DRUGS", "DRUG", "commercial_drugs", "id,ten_thuoc,ngay_het_han_so_dang_ky",
                        "ten_thuoc", "ngay_het_han_so_dang_ky", true, Map.of("is_het_han", "eq.true"))
        );
        int size = page == null ? PREVIEW_SIZE : PAGE_SIZE;
        int offset = page == null ? 0 : (page - 1) * size;
        List<CompletableFuture<SourceResult>> requests = sources.stream()
                .map(source -> CompletableFuture.supplyAsync(() -> fetchSource(source,
                        "ALL".equals(group) || group.equals(source.group()) ? offset + size : 0, asOf), executor))
                .toList();

        Map<String, Long> totals = new LinkedHashMap<>();
        totals.put("PHARMACISTS", 0L);
        totals.put("REPORTS", 0L);
        totals.put("DRUGS", 0L);
        Map<String, Long> availableTotals = new LinkedHashMap<>(totals);
        List<String> failedSources = new ArrayList<>();
        List<Task> tasks = new ArrayList<>();
        long knownCount = 0;
        for (int index = 0; index < sources.size(); index++) {
            Source source = sources.get(index);
            SourceResult result = requests.get(index).join();
            if (result.count() == null) {
                totals.put(source.group(), null);
                failedSources.add(source.kind());
            } else {
                totals.computeIfPresent(source.group(), (key, count) -> count + result.count());
                availableTotals.merge(source.group(), result.count(), Long::sum);
                knownCount += result.count();
                tasks.addAll(result.tasks());
            }
        }
        availableTotals.put("ALL", knownCount);
        totals.put("ALL", failedSources.isEmpty() ? knownCount : null);
        List<Task> items = tasks.stream()
                .sorted(Comparator.comparing(Task::overdue).reversed()
                        .thenComparing(OperationsAttentionService::dateForSort)
                        .thenComparing(Task::kind)
                        .thenComparing(Task::id))
                .skip(offset).limit(size).toList();
        return Map.of("asOf", asOf.toString(), "today", today.toString(), "totals", totals,
                "availableTotals", availableTotals, "failedSources", failedSources, "items", items, "pageSize", size);
    }

    private SourceResult fetchSource(Source source, int limit, Instant asOf) {
        try {
            List<Task> tasks = new ArrayList<>();
            long count = 0;
            int offset = 0;
            do {
                int start = offset;
                var request = supabase.asAdmin().get().uri(uri -> {
                    uri.path("/rest/v1/" + source.table()).queryParam("select", source.select())
                            .queryParam("order", source.dateColumn() + ".asc.nullslast,id.asc")
                            .queryParam("limit", Math.max(1, Math.min(BATCH_SIZE, limit - start)))
                            .queryParam("offset", start);
                    source.filters().forEach(uri::queryParam);
                    if (!source.expiry()) uri.queryParam("created_at", "lt." + asOf);
                    return uri.build();
                }).accept(MediaType.APPLICATION_JSON);
                if (start == 0) request.header("Prefer", "count=exact");
                var response = request.retrieve().toEntity(ROWS);
                if (start == 0) count = DashboardService.requireExactCount(response.getHeaders().getFirst("Content-Range"));
                List<Map<String, Object>> rows = response.getBody();
                if (rows == null || rows.isEmpty()) {
                    if (start < Math.min(count, limit)) throw new IllegalStateException("Incomplete queue page");
                    break;
                }
                if (limit > 0) {
                    rows.forEach(row -> tasks.add(toTask(source, row, asOf)));
                }
                offset += rows.size();
            } while (offset < Math.min(count, limit));
            return new SourceResult(count, tasks);
        } catch (RuntimeException e) {
            log.warn("[dashboard/attention/{}] {}", source.kind(), e.getMessage());
            return new SourceResult(null, List.of());
        }
    }

    private static Task toTask(Source source, Map<String, Object> row, Instant asOf) {
        String id = row.get("id").toString();
        String targetId = "CREDENTIAL".equals(source.kind()) ? row.get("user_id").toString() : id;
        String rawLabel = (String) row.get(source.labelColumn());
        String label = switch (source.kind()) {
            case "APPLICATION" -> rawLabel != null ? "Hồ sơ CCHN " + rawLabel : "Hồ sơ đăng ký dược sĩ";
            case "CREDENTIAL" -> rawLabel != null ? rawLabel : "Chứng chỉ dược sĩ";
            case "REPORT" -> rawLabel != null ? rawLabel : "Khiếu nại đang xử lý";
            default -> rawLabel != null ? rawLabel : "Thuốc hết hạn số đăng ký";
        };
        String date = (String) row.get(source.dateColumn());
        boolean overdue = source.expiry() || (date != null && !parseDate(date).plus(WAIT_LIMIT).isAfter(asOf));
        return new Task(id, targetId, source.kind(), label, date, overdue);
    }

    private static Instant dateForSort(Task task) {
        return task.date() == null ? Instant.MAX : parseDate(task.date());
    }

    private static Instant parseDate(String date) {
        return date.length() == 10 ? LocalDate.parse(date).atStartOfDay(VN_ZONE).toInstant()
                : OffsetDateTime.parse(date).toInstant();
    }
}
