package com.dfoi.drfamilyoi.service;

import com.dfoi.drfamilyoi.call.ZegoCallback;
import com.dfoi.drfamilyoi.call.ZegoProperties;
import com.dfoi.drfamilyoi.call.ZegoRecordingClient;
import com.dfoi.drfamilyoi.call.ZegoRecordingProperties;
import com.dfoi.drfamilyoi.consultation.ConsultationRpc;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import com.dfoi.drfamilyoi.supabase.SupabaseProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

import static com.dfoi.drfamilyoi.consultation.ConsultationRpc.args;
import static com.dfoi.drfamilyoi.consultation.ConsultationRpc.uuid;

/**
 * fix #3 — ghi âm cuộc gọi tư vấn để Admin nghe lại khi xử lý khiếu nại (migration 119 của mobile).
 *
 * <ul>
 *   <li>{@link #startQuietly}: bên được gọi nghe máy ({@code join}) → chiếm dòng cho cuộc gọi rồi gọi StartRecord ở
 *       nền. Không bao giờ làm hỏng cuộc gọi: thiếu cấu hình, thiếu bảng, Zego lỗi — chỉ log.</li>
 *   <li>{@link #callback}: Zego báo tải tệp xong (event_type 1) → ghi đường dẫn / dung lượng / thời lượng.</li>
 *   <li>{@link #purge}: cron mỗi ngày — xoá tệp quá 30 ngày của phiên không có khiếu nại đang mở.</li>
 *   <li>{@link #forReport}: URL ký 1 giờ cho Admin nghe trên trang khiếu nại.</li>
 * </ul>
 */
@Service
public class CallRecordingService {

    private static final Logger log = LoggerFactory.getLogger(CallRecordingService.class);
    static final int SIGNED_SECONDS = 3600;

    private final ConsultationRpc rpc;
    private final SupabaseClients supabase;
    private final SupabaseProperties supabaseProps;
    private final ZegoProperties zego;
    private final ZegoRecordingProperties rec;
    private final ZegoRecordingClient client;
    private final Executor background;

    @Autowired
    public CallRecordingService(ConsultationRpc rpc, SupabaseClients supabase, SupabaseProperties supabaseProps,
                                ZegoProperties zego, ZegoRecordingProperties rec, ZegoRecordingClient client) {
        this(rpc, supabase, supabaseProps, zego, rec, client, Executors.newVirtualThreadPerTaskExecutor());
    }

    CallRecordingService(ConsultationRpc rpc, SupabaseClients supabase, SupabaseProperties supabaseProps,
                         ZegoProperties zego, ZegoRecordingProperties rec, ZegoRecordingClient client,
                         Executor background) {
        this.rpc = rpc;
        this.supabase = supabase;
        this.supabaseProps = supabaseProps;
        this.zego = zego;
        this.rec = rec;
        this.client = client;
        this.background = background;
    }

    public boolean enabled() {
        return zego != null && zego.configured() && rec != null && rec.configured();
    }

    /** Gọi sau khi {@code call_join} thành công. Trả ngay; việc gọi Zego chạy ở nền. */
    public void startQuietly(String callId, String actor) {
        if (!enabled() || callId == null || callId.isBlank()) return;
        background.execute(() -> start(callId, actor));
    }

    void start(String callId, String actor) {
        try {
            JsonNode claimed = rpc.call("call_recording_start", args("p_call", callId, "p_actor", actor));
            if (claimed == null || claimed.isNull() || claimed.asString("").isBlank()) return; // đã có bản ghi
        } catch (RuntimeException e) {
            log.warn("[recording] claim {} {}", callId, e.getClass().getSimpleName());
            return;
        }
        try {
            String task = client.start(zego, rec, callId);
            rpc.call("call_recording_started", args("p_call", callId, "p_task", task));
        } catch (RuntimeException e) {
            log.warn("[recording] start {} {}", callId, e.getMessage());
            try {
                rpc.call("call_recording_failed", args("p_call", callId, "p_error", String.valueOf(e.getMessage())));
            } catch (RuntimeException ignored) {
                // dòng STARTING ở lại; purge vẫn dọn sau 30 ngày
            }
        }
    }

    /** Callback trạng thái của Cloud Recording. Chữ ký giống callback phòng: sha1(sort(secret, timestamp, nonce)). */
    public HttpStatus callback(JsonNode body) {
        if (body == null || !body.isObject()) return HttpStatus.BAD_REQUEST;
        Map<String, String> sig = new HashMap<>();
        for (String k : new String[] {"timestamp", "nonce", "signature"}) {
            JsonNode v = body.path(k);
            if (v.isValueNode()) sig.put(k, v.asString());
        }
        if (!ZegoCallback.verify(zego.callbackSecret(), sig, Instant.now())) return HttpStatus.UNAUTHORIZED;
        String task = body.path("task_id").asString("");
        int event = body.path("event_type").asInt(-1);
        if (event == 1 && !task.isBlank()) {
            String folder = body.path("room_id").asString("");
            for (JsonNode f : body.path("detail").path("file_info")) {
                String file = f.path("file_id").asString("");
                if (file.isBlank()) continue;
                String path = folder.isBlank() ? file : folder + "/" + file;
                try {
                    rpc.call("call_recording_uploaded", args("p_task", task, "p_path", path,
                            "p_bytes", f.path("file_size").asLong(0), "p_duration_ms", f.path("duration").asLong(0)));
                } catch (RuntimeException e) {
                    log.warn("[recording] uploaded {} {}", task, e.getClass().getSimpleName());
                    return HttpStatus.BAD_GATEWAY; // Zego thử lại
                }
            }
        } else if (event == 2 && !task.isBlank()) {
            log.warn("[recording] task {} ended abnormally: {}", task, body.path("message").asString(""));
        }
        return HttpStatus.OK;
    }

    /** {@code POST /jobs/recordings/purge}. */
    public Map<String, Object> purge() {
        JsonNode rows = rpc.call("claim_expired_call_recordings", args());
        List<String> paths = new ArrayList<>();
        if (rows != null) {
            for (JsonNode r : rows) {
                String p = r.path("storage_path").asString("");
                if (!p.isBlank()) paths.add(p);
            }
        }
        int removed = 0;
        for (int i = 0; i < paths.size(); i += 100) {
            List<String> batch = paths.subList(i, Math.min(paths.size(), i + 100));
            try {
                supabase.asAdmin().method(HttpMethod.DELETE)
                        .uri("/storage/v1/object/" + rec.bucketName())
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(Map.of("prefixes", batch))
                        .retrieve().toBodilessEntity();
                removed += batch.size();
            } catch (RuntimeException e) {
                log.warn("[recording] purge batch {}", e.getClass().getSimpleName());
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("expired", rows == null ? 0 : rows.size());
        out.put("filesRemoved", removed);
        return out;
    }

    /** Bản ghi của phiên gắn với khiếu nại, mỗi bản READY có URL ký 1 giờ. Controller kiểm ADMIN trước. */
    public List<Map<String, Object>> forReport(String reportId) {
        JsonNode rows = rpc.call("report_call_recordings", args("p_report", uuid(reportId, "report id")));
        List<Map<String, Object>> out = new ArrayList<>();
        if (rows == null) return out;
        for (JsonNode r : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.path("id").asString());
            m.put("callId", r.path("call_id").asString());
            m.put("callType", r.path("call_type").asString(null));
            m.put("startedAt", r.path("started_at").asString(null));
            m.put("connectedAt", r.path("connected_at").asString(null));
            m.put("endedAt", r.path("ended_at").asString(null));
            m.put("status", r.path("status").asString());
            m.put("sizeBytes", r.path("size_bytes").isNull() ? null : r.path("size_bytes").asLong());
            m.put("durationSeconds", r.path("duration_ms").isNull() ? null : r.path("duration_ms").asLong() / 1000);
            m.put("expiresAt", r.path("expires_at").asString(null));
            String path = r.path("storage_path").asString("");
            m.put("url", "READY".equals(r.path("status").asString()) && !path.isBlank() ? sign(path) : null);
            out.add(m);
        }
        return out;
    }

    private String sign(String path) {
        try {
            JsonNode r = supabase.asAdmin().post()
                    .uri("/storage/v1/object/sign/" + rec.bucketName() + "/" + path)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("expiresIn", SIGNED_SECONDS))
                    .retrieve().body(JsonNode.class);
            String rel = r == null ? "" : r.path("signedURL").asString("");
            if (rel.isBlank()) return null;
            return supabaseProps.url().replaceAll("/+$", "") + "/storage/v1" + (rel.startsWith("/") ? rel : "/" + rel);
        } catch (RuntimeException e) {
            log.warn("[recording] sign {}", e.getClass().getSimpleName());
            return null;
        }
    }
}
