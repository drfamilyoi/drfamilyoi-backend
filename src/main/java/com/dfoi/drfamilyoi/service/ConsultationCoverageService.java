package com.dfoi.drfamilyoi.service;

import com.dfoi.drfamilyoi.consultation.*;
import com.dfoi.drfamilyoi.consultation.ConsultationCoverageReader.*;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import java.time.Clock;
import java.time.Instant;
import java.util.*;

@Service
public class ConsultationCoverageService {
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Coverage(boolean covered, String source, @JsonProperty("package") String packageCode, Instant endsAt) {}
    private final ConsultationCoverageReader reader;
    private final ConsultationRpc rpc;
    private final Clock clock;
    @Autowired public ConsultationCoverageService(ConsultationCoverageReader reader, ConsultationRpc rpc) {
        this(reader, rpc, Clock.systemUTC());
    }
    public ConsultationCoverageService(ConsultationCoverageReader reader, ConsultationRpc rpc, Clock clock) {
        this.reader = reader; this.rpc = rpc; this.clock = clock;
    }

    public Coverage eligibility(Jwt jwt) {
        if (jwt == null) throw new ConsultationFailure(401,1101,"unauthenticated");
        if (jwt.getSubject() == null || !ConsultationRpc.UUID_TEXT.matcher(jwt.getSubject()).matches())
            throw new ConsultationFailure(400,4001,"canonical UUID required");
        UUID actor = UUID.fromString(jwt.getSubject());
        Instant now = clock.instant();
        try {
            boolean before = covered(actor);
            Snapshot first = reader.read(actor,now);
            Coverage result = resolve(actor,now,first);
            // A bounded consistency check, not a transaction: changes or clock/RPC disagreement fail closed.
            Snapshot second = reader.read(actor,now);
            boolean after = covered(actor);
            if (!first.equals(second) || before != after || after != result.covered())
                throw new IllegalStateException("coverage changed");
            return result;
        } catch (RuntimeException e) {
            throw new ConsultationFailure(503,4003,"eligibility unavailable");
        }
    }
    private boolean covered(UUID actor) {
        var value = rpc.call("consultation_covered", ConsultationRpc.args("p_user",actor.toString()));
        if (value == null || !value.isBoolean()) throw new IllegalStateException("invalid coverage authority");
        return value.asBoolean();
    }

    private Coverage resolve(UUID actor, Instant now, Snapshot snapshot) {
        var catalog = new HashMap<String,ConsultationCoverageReader.Package>();
        var ranks = new HashSet<Integer>();
        for (var p : snapshot.packages()) {
            if (catalog.put(p.code(),p) != null || !ranks.add(p.sort()))
                throw new IllegalStateException("ambiguous catalog");
        }
        // FREE is active_package's fallback; without a finite subscription it has no known expiry.
        if (!catalog.containsKey("FREE") || catalog.get("FREE").includesConsultation())
            throw new IllegalStateException("invalid fallback");
        var owners = new TreeSet<>(snapshot.hosts()); owners.add(actor);
        for (var p : snapshot.periods()) {
            if (!owners.contains(p.owner()) || !catalog.containsKey(p.code()) || !p.start().isBefore(p.end()))
                throw new IllegalStateException("invalid period");
        }
        // Match active_package's highest-sort selection before checking includes_consultation.
        var current = new TreeMap<UUID,ConsultationCoverageReader.Package>();
        var windows = new ArrayList<Window>();
        var byOwner = new HashMap<UUID,List<Period>>();
        for (var period : snapshot.periods()) byOwner.computeIfAbsent(period.owner(),key -> new ArrayList<>()).add(period);
        for (var owner : owners) {
            // Sweep changes once, rather than scan all purchased periods at every boundary.
            var events = new TreeMap<Instant,Map<String,Integer>>();
            events.put(now,new HashMap<>());
            for (var p : byOwner.getOrDefault(owner,List.of())) {
                if (!p.end().isAfter(now)) continue;
                Instant start = p.start().isBefore(now) ? now : p.start();
                events.computeIfAbsent(start,key -> new HashMap<>()).merge(p.code(),1,Integer::sum);
                events.computeIfAbsent(p.end(),key -> new HashMap<>()).merge(p.code(),-1,Integer::sum);
            }
            var points = new ArrayList<>(events.keySet());
            var counts = new HashMap<String,Integer>();
            var active = new TreeMap<Integer,ConsultationCoverageReader.Package>();
            for (int i=0; i+1<points.size(); i++) {
                Instant start = points.get(i), end = points.get(i+1);
                events.get(start).forEach((code,delta) -> {
                    int count = counts.merge(code,delta,Integer::sum);
                    var pkg = catalog.get(code);
                    if (count > 0) active.put(pkg.sort(),pkg); else active.remove(pkg.sort());
                });
                var selected = active.isEmpty() ? catalog.get("FREE") : active.lastEntry().getValue();
                if (selected.includesConsultation()) {
                    windows.add(new Window(start,end));
                    if (start.equals(now)) current.put(owner,selected);
                }
            }
        }
        if (current.isEmpty()) return new Coverage(false,null,null,null);
        UUID selected = current.containsKey(actor) ? actor : current.entrySet().stream()
                .sorted(Comparator.<Map.Entry<UUID,ConsultationCoverageReader.Package>>comparingInt(e -> e.getValue().sort())
                        .reversed().thenComparing(Map.Entry::getKey)).findFirst().orElseThrow().getKey();
        Instant end = now;
        windows.sort(Comparator.comparing(Window::start).thenComparing(Window::end));
        for (var window : windows) {
            if (window.start().isAfter(end)) break;
            if (window.end().isAfter(end)) end = window.end();
        }
        if (!end.isAfter(now)) throw new IllegalStateException("missing expiry");
        return new Coverage(true,selected.equals(actor) ? "OWN" : "FAMILY",current.get(selected).code(),end);
    }
    private record Window(Instant start, Instant end) {}
}
