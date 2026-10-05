package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.service.FamilyInviteService;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/** Family group pushes. Inviting, accepting and leaving stay in Supabase (migrations 042, 043). */
@RestController
public class FamilyController {

    private final FamilyInviteService invites;

    public FamilyController(FamilyInviteService invites) {
        this.invites = invites;
    }

    /** The app calls this right after {@code invite_family_member_by_email}; 202 whether or not a push went out. */
    @PostMapping("/family/invites/{id}/notify")
    public ResponseEntity<Map<String, Boolean>> notifyInvitee(@AuthenticationPrincipal Jwt jwt, @PathVariable String id) {
        return ResponseEntity.accepted().body(Map.of("sent", invites.notifyInvitee(jwt, id)));
    }
}
