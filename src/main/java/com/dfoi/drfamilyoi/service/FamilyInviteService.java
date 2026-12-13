package com.dfoi.drfamilyoi.service;

import com.dfoi.drfamilyoi.exception.HttpError;
import com.dfoi.drfamilyoi.jobs.FcmClient;
import com.dfoi.drfamilyoi.jobs.Notification;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Backs {@code POST /family/invites/{id}/notify}: the push that tells someone they have a family
 * invite (migration 043's {@code invite_family_member_by_email}). The invite itself is made by the app
 * straight in Supabase; this only rings the invitee's phone, which needs the FCM key the app cannot hold.
 *
 * Whose invite it is comes from RLS, read with the caller's own token ("invites caregiver manage", 022;
 * "invites deputy read", 130, for a deputy who sent an invite of the host's group):
 * a caller only ever finds their own. The invitee's FCM token is another user's row, so that one read is
 * {@code service_role}.
 */
@Service
public class FamilyInviteService {

    private static final Logger log = LoggerFactory.getLogger(FamilyInviteService.class);
    static final Duration RESEND = Duration.ofMinutes(10);
    public static final String CHANNEL = "family_invites";
    public static final String TYPE = "FAMILY_INVITE";
    private static final Pattern UUID_TEXT =
            Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

    private final SupabaseClients supabase;
    private final FcmClient fcm;
    // caller>invitee → last push. ponytail: per-instance memory — a restart or a second instance lets one
    // extra push through. A column on family_invites if that ever matters.
    private final Map<String, Instant> lastSent = new ConcurrentHashMap<>();

    public FamilyInviteService(SupabaseClients supabase, FcmClient fcm) {
        this.supabase = supabase;
        this.fcm = fcm;
    }

    /**
     * @return true when a push went out. False — still a success for the caller — when the invitee has no
     *         device, was pushed less than {@link #RESEND} ago, or FCM failed: the invite is already waiting
     *         on their S11 either way.
     */
    public boolean notifyInvitee(Jwt jwt, String inviteId) {
        // UUID.fromString alone takes "1-2-3-4-5", which PostgREST then rejects as a 500.
        if (!UUID_TEXT.matcher(inviteId).matches()) throw HttpError.badRequest("invalid invite id");
        String caller = jwt.getSubject();
        Instant now = Instant.now();
        String found = pendingInvitee(jwt, inviteId, "caregiver_id", caller, now);
        // Migration 130 (DFOI-439): a deputy ("phó nhóm") sends invites that belong to the host; the row's
        // invited_by is the deputy and RLS ("invites deputy read") shows it to them. Before 130 the column
        // does not exist and PostgREST answers 400, which is simply "not found" here.
        if (found.isBlank()) {
            try {
                found = pendingInvitee(jwt, inviteId, "invited_by", caller, now);
            } catch (RuntimeException e) {
                log.debug("[family/notify] invited_by lookup: {}", e.getMessage());
            }
        }
        final String invitee = found;
        // Not theirs, not pending, expired, or a code/QR invite with nobody to ring.
        if (invitee.isBlank()) throw new HttpError(HttpStatus.NOT_FOUND, "invite not found");

        // Keyed on who rings whom, not the invite: before 045 a caller could insert invite rows of their own.
        boolean[] won = {false};
        lastSent.compute(caller + ">" + invitee, (k, previous) -> {
            if (previous != null && previous.plus(RESEND).isAfter(now)) return previous;
            won[0] = true;
            return now;
        });
        if (!won[0]) return false;
        // ponytail: O(n) sweep per push; household scale. A scheduled cleanup if it ever shows up.
        lastSent.values().removeIf(t -> t.plus(RESEND).isBefore(now));

        try {
            JsonNode users = supabase.asAdmin().get()
                    .uri(u -> u.path("/rest/v1/users")
                            .queryParam("select", "id,full_name,fcm_token")
                            .queryParam("id", "in.(" + invitee + "," + caller + ")")
                            .build())
                    .retrieve().body(JsonNode.class);
            String token = "", from = "";
            if (users != null) {
                for (JsonNode u : users) {
                    if (invitee.equals(u.path("id").asString(""))) token = u.path("fcm_token").asString("");
                    else from = u.path("full_name").asString("");
                }
            }
            if (token.isBlank()) return false;
            String body = (from.isBlank() ? "Một người" : from)
                    + " mời bạn vào nhóm gia đình trên DrFamilyOi. Mở tab Gia đình để chấp nhận hoặc từ chối.";
            return fcm.send(new Notification(token, "Lời mời vào nhóm gia đình", body, Map.of("type", TYPE), CHANNEL));
        } catch (RuntimeException e) {
            // FCM not configured, Supabase down: the invite is saved and waits on S11, so this is not the caller's error.
            log.warn("[family/notify] {}", e.getMessage());
            return false;
        }
    }

    /** invitee_id of the caller's pending, unexpired invite matched on {@code column = caller}, or "". */
    private String pendingInvitee(Jwt jwt, String inviteId, String column, String caller, Instant now) {
        JsonNode rows = supabase.asUser(jwt).get()
                .uri(u -> u.path("/rest/v1/family_invites")
                        .queryParam("select", "invitee_id")
                        .queryParam("id", "eq." + inviteId)
                        .queryParam(column, "eq." + caller)
                        .queryParam("status", "eq.pending")
                        .queryParam("expires_at", "gt." + now)   // my_family_invites() hides expired ones too
                        .build())
                .retrieve().body(JsonNode.class);
        return rows != null && rows.size() == 1 ? rows.get(0).path("invitee_id").asString("") : "";
    }
}
