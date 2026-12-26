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
@RequestMapping("/api/v1")
class Geofences {
    private final JdbcClient db;
    private final TicketAccess clock;
    private final Map<String,Trace.Stop> stations=new HashMap<>();
    private final Map<String,Set<String>> index=new HashMap<>();

    Geofences(JdbcClient db,TicketAccess clock) {
        this.db=db;
        this.clock=clock;
        var stops=db.sql("SELECT code,name,lat,lon,demo_radius AS radius,now() AS arrival,0 AS seq FROM station")
                .query(Trace.Stop.class).list();
        for(var stop:stops) {
            stations.put(stop.code(),stop);
            for(String cell:Trace.cells(stop.point(),stop.radius()))
                index.computeIfAbsent(cell,k->new HashSet<>()).add(stop.code());
        }
    }

    record Check(@NotBlank String station,@Valid Trace.Fix fix,boolean consent,
                 @Pattern(regexp="INSIDE|EDGE|OUTSIDE|POOR") String scenario,boolean retry) {}
    record Zone(Trace.Result trace,String nearest,String name,boolean simulated) {}

    Set<String> candidates(Trace.Fix fix) {
        Set<String> result=new HashSet<>();
        if(fix.accuracy()<=500) for(String token:Trace.cells(fix.point(),Math.max(5,fix.accuracy())))
            result.addAll(index.getOrDefault(token,Set.of()));
        return result;
    }

    @PostMapping("/eligibility")
    @Transactional
    public Zone check(Principal p,@Valid @RequestBody Check check) {
        var station=stations.get(check.station);
        if(station==null) throw error(404,"Unknown station.");
        Instant now=clock.now();
        var fix=check.fix;
        if(check.scenario!=null) {
            if(fix!=null) throw error(400,"Choose one location source.");
            double shift=switch(check.scenario) {
                case "EDGE" -> station.radius()/111195.0;
                case "OUTSIDE" -> .012;
                default -> 0;
            };
            fix=new Trace.Fix(station.lat()+shift,station.lon(),check.scenario.equals("POOR")?700:30,now);
        } else if(!check.consent || fix==null) throw error(422,"Location permission required for this check.");
        fix.validate(now);
        var point=fix.point();
        var possible=candidates(fix);
        var nearest=stations.values().stream().min(Comparator.comparingDouble(s->Trace.distance(point,s.point()))).orElseThrow();
        var trace=Trace.evaluate(station,fix,null,List.of(),possible.contains(check.station),false,check.retry?1:0,now);
        if(check.scenario==null) db.sql("""
            INSERT INTO consent(owner_id,purpose,version,withdrawn_at) VALUES(?,'ONE_TIME_STATION','1',clock_timestamp())
            """).param(uid(p)).update();
        log(trace,check.scenario==null?"BOOKING":"DEMO");
        return new Zone(trace,nearest.code(),nearest.name(),check.scenario!=null);
    }

    // Deliberately omit coordinates, S2 tokens, stations and account identifiers from research logs.
    void log(Trace.Result result,String mode) {
        db.sql("""
            INSERT INTO decision(subject_digest,policy_id,model_version,metrics,action,reasons,delete_after)
            SELECT ?,id,'trace-shadow-1',jsonb_build_object('coverage',?::float8,'support',?::float8,'mode',?::text),
                ?,ARRAY[?],clock_timestamp()+interval '30 days' FROM policy WHERE kind='TRACE' AND version='shadow-1'
            """).params(digest(UUID.randomUUID().toString()),result.coverage(),result.support(),mode,result.action(),result.reason()).update();
    }
}
