package in.loco;

import java.security.Principal;
import java.time.*;
import java.util.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import static in.loco.Identity.*;

@RestController
@Profile("demo")
@RequestMapping("/api/v1/admin")
class Operations {
    private final JdbcClient db;
    Operations(JdbcClient db){this.db=db;}

    record Summary(int orders,int paid,int held,long gross,long refunded,int riders,int stations,int activeJourneys) {}
    record Train(long id,String service,String name,String line,String product,String status,
                 Instant departure,String origin,String destination,int confirmed,int held) {}
    record Signals(int scored,int flagged,int pending,int traceChecks,int traceWarnings,double averageMicros) {}
    record CaseRow(UUID id,Instant createdAt,double risk,String reason) {}
    record Change(Instant createdAt,String entity,String ref,String action,String reason) {}
    record Board(LocalDate date,Summary summary,List<Train> trains,Signals signals,List<CaseRow> cases,List<Change> changes) {}
    record Sales(@NotNull @Pattern(regexp="OPEN|CLOSED") String status,@NotBlank @Size(max=160) String reason) {}
    record Resolution(@NotNull @Pattern(regexp="DISMISSED|INVESTIGATED") String outcome,@NotBlank @Size(max=160) String reason) {}

    @GetMapping
    @Transactional(readOnly=true,isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Board board(@RequestParam LocalDate date) {
        var summary=db.sql("""
            SELECT count(*)::int AS orders,
            count(*) FILTER(WHERE p.state IN ('CAPTURED','REFUNDED'))::int AS paid,
            count(*) FILTER(WHERE b.state='HELD' AND b.hold_until>now())::int AS held,
            coalesce(sum(b.total) FILTER(WHERE p.state IN ('CAPTURED','REFUNDED')),0)::bigint AS gross,
            coalesce(sum(b.refunded),0)::bigint AS refunded,
            (SELECT count(*)::int FROM account_role WHERE role='PASSENGER') AS riders,
            (SELECT count(*)::int FROM station) AS stations,
            (SELECT count(*)::int FROM journey WHERE ended_at IS NULL AND mode='LIVE') AS active_journeys
            FROM booking b LEFT JOIN payment p ON p.booking_id=b.id
            """).query(Summary.class).single();
        var trains=db.sql("""
            SELECT r.id,r.service,s.name,s.line,s.product,r.status,
              (SELECT departure FROM stop WHERE run_id=r.id ORDER BY seq LIMIT 1) AS departure,
              (SELECT station FROM stop WHERE run_id=r.id ORDER BY seq LIMIT 1) AS origin,
              (SELECT station FROM stop WHERE run_id=r.id ORDER BY seq DESC LIMIT 1) AS destination,
              count(e.id) FILTER(WHERE e.state='CONFIRMED')::int AS confirmed,
              count(e.id) FILTER(WHERE e.state='PENDING' AND b.state='HELD' AND b.hold_until>now())::int AS held
            FROM run r JOIN service s ON r.service=s.code LEFT JOIN leg l ON l.run_id=r.id
              LEFT JOIN booking b ON b.id=l.booking_id LEFT JOIN entitlement e ON e.leg_id=l.id
            WHERE r.service_day=? GROUP BY r.id,s.code ORDER BY departure
            """).param(date).query(Train.class).list();
        var signals=db.sql("""
            SELECT count(*) FILTER(WHERE model_version LIKE 'booking-lr-%')::int AS scored,
              count(*) FILTER(WHERE model_version LIKE 'booking-lr-%' AND action='REVIEW')::int AS flagged,
              (SELECT count(*)::int FROM review_case WHERE resolved_at IS NULL) AS pending,
              count(*) FILTER(WHERE model_version='trace-shadow-1')::int AS trace_checks,
              count(*) FILTER(WHERE model_version='trace-shadow-1' AND action='REVIEW')::int AS trace_warnings,
              coalesce(avg((metrics->>'inferenceUs')::float8),0) AS average_micros
            FROM decision WHERE delete_after>now()
            """).query(Signals.class).single();
        var cases=db.sql("""
            SELECT c.id,d.created_at,(d.metrics->>'score')::float8 AS risk,d.reasons[1] AS reason
            FROM review_case c JOIN decision d ON c.decision_id=d.id
            WHERE c.resolved_at IS NULL AND d.delete_after>now() ORDER BY risk DESC,d.created_at LIMIT 50
            """).query(CaseRow.class).list();
        var changes=db.sql("""
            SELECT created_at,entity,ref,action,details->>'reason' AS reason FROM audit_event
            WHERE entity IN ('RUN','REVIEW') ORDER BY id DESC LIMIT 12
            """).query(Change.class).list();
        return new Board(date,summary,trains,signals,cases,changes);
    }

    private void log(Principal p,String type,String ref,String action,String reason) {
        db.sql("""
            INSERT INTO audit_event(actor,entity,ref,action,details)
            VALUES(?,?,?,?,jsonb_build_object('reason',?::text))
            """).params(uid(p),type,ref,action,reason.strip()).update();
    }

    @PostMapping("/runs/{id}")
    @Transactional
    public void sales(Principal p,@PathVariable long id,@Valid @RequestBody Sales change) {
        // Only new sales change. Existing issued tickets and fare holds retain their rights.
        String prior=change.status.equals("OPEN")?"CLOSED":"OPEN";
        String run=db.sql("""
            UPDATE run r SET status=? WHERE id=? AND status=? AND
              (SELECT min(departure) FROM stop WHERE run_id=r.id)>clock_timestamp()
            RETURNING service||' · '||service_day
            """).params(change.status,id,prior).query(String.class).optional()
            .orElseThrow(()->error(409,"Service departed or status changed. Refresh the board."));
        log(p,"RUN",run,change.status,change.reason);
    }

    @PostMapping("/reviews/{id}")
    @Transactional
    public void resolve(Principal p,@PathVariable UUID id,@Valid @RequestBody Resolution resolution) {
        if(db.sql("""
            UPDATE review_case SET reviewer=?,resolution=?,resolved_at=clock_timestamp()
            WHERE id=? AND resolved_at IS NULL
            """).params(uid(p),resolution.outcome,id).update()!=1) throw error(409,"Case already closed or unavailable.");
        log(p,"REVIEW",id.toString(),resolution.outcome,resolution.reason);
    }
}
