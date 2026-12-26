package in.loco;

import java.security.Principal;
import java.time.*;
import java.util.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.crypto.encrypt.*;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import static in.loco.Identity.*;

@RestController
@Profile("demo")
@RequestMapping("/api/v1/tickets/{ticket}/journey")
@Transactional
class Guardian {
    private final JdbcClient db;
    private final TicketAccess tickets;
    private final Geofences zones;
    private final BytesEncryptor cipher;
    private final ObjectMapper json;

    Guardian(JdbcClient db,TicketAccess tickets,Geofences zones,ObjectMapper json,@Value("${LOCO_DATA_KEY}") String key) {
        this.db=db; this.tickets=tickets; this.zones=zones; this.json=json;
        this.cipher=Encryptors.stronger(key,"4c4f434f2d6669782d7631");
    }

    record Start(boolean simulation,boolean consent) {}
    record Update(@NotNull UUID id,@Valid Trace.Fix fix,boolean deviation) {}
    record Session(UUID id,String mode,String state,int lastStop,UUID consentId,int skipCount,String alert) {}
    record View(Session session,List<String> stops,boolean live,Trace.Result trace) {}

    private Session active(UUID ticket) {
        return db.sql("""
            SELECT id,mode,state,last_stop,consent_id,skip_count,alert FROM journey
            WHERE ticket_id=? AND ended_at IS NULL FOR UPDATE
            """).param(ticket).query(Session.class).optional().orElse(null);
    }
    private View view(TicketAccess.Pass pass,Session session,Trace.Result trace){
        return new View(session,tickets.route(pass).stream().map(Trace.Stop::name).toList(),pass.live(tickets.now()),trace);
    }

    @GetMapping
    public View current(Principal p,@PathVariable UUID ticket) {
        var pass=tickets.owned(ticket,uid(p));
        pass.valid(tickets.now());
        return view(pass,active(ticket),null);
    }

    @PostMapping
    public View start(Principal p,@PathVariable UUID ticket,@RequestBody Start request) {
        var pass=tickets.owned(ticket,uid(p));
        Instant now=tickets.now();
        pass.valid(now);
        if(active(ticket)!=null) throw error(409,"A journey is already open. Reopen Journey Guardian.");
        if(!request.simulation && (!request.consent || !pass.live(now)))
            throw error(409,"Live tracking requires consent and an active travel window.");
        UUID consent=null;
        if(!request.simulation) {
            consent=db.sql("INSERT INTO consent(owner_id,purpose,version) VALUES(?,'JOURNEY','1') RETURNING id")
                    .param(uid(p)).query(UUID.class).single();
            db.sql("UPDATE ticket SET state='IN_JOURNEY' WHERE id=?").param(ticket).update();
        }
        db.sql("""
            INSERT INTO journey(ticket_id,state,mode,started_at,consent_id)
            VALUES(?,'STARTED',?,clock_timestamp(),?)
            """).params(ticket,request.simulation?"DEMO":"LIVE",consent).update();
        return view(pass,active(ticket),null);
    }

    private Trace.Fix last(UUID id) {
        return db.sql("SELECT fix_cipher FROM observation WHERE journey_id=? AND delete_after>now() ORDER BY observed_at DESC LIMIT 1")
            .param(id).query((rs,n)->{
                try { return json.readValue(cipher.decrypt(rs.getBytes(1)),Trace.Fix.class); }
                catch(java.io.IOException e) { throw new IllegalStateException(e); }
            })
            .optional().orElse(null);
    }
    private void save(Session session,Trace.Fix fix) throws Exception {
        db.sql("DELETE FROM observation WHERE journey_id=?").param(session.id).update();
        db.sql("""
            INSERT INTO observation(consent_id,journey_id,observed_at,fix_cipher,delete_after)
            VALUES(?,?,?,?,clock_timestamp()+interval '15 minutes')
            """).params(session.consentId,session.id,java.sql.Timestamp.from(fix.time()),
                cipher.encrypt(json.writeValueAsBytes(fix))).update();
    }

    @PostMapping("/observations")
    @Transactional(rollbackFor=Exception.class)
    public View observe(Principal p,@PathVariable UUID ticket,@Valid @RequestBody Update update) throws Exception {
        var pass=tickets.owned(ticket,uid(p));
        var now=tickets.now();
        pass.valid(now);
        var session=active(ticket);
        if(session==null || !session.id.equals(update.id)) throw error(409,"This journey is no longer active.");
        var route=tickets.route(pass);
        boolean demo=session.mode.equals("DEMO");
        Trace.Fix fix,previous;
        if(demo) {
            if(update.fix!=null) throw error(400,"Rehearsal uses synthetic readings only.");
            var next=route.get(session.lastStop);
            // Advance the simulated clock by the scheduled gap, without saving any fake GPS data.
            previous=session.lastStop==0?null:route.get(session.lastStop-1).sample(
                now.minus(Duration.between(route.get(session.lastStop-1).arrival(),next.arrival())));
            fix=update.deviation ? new Trace.Fix(next.lat()+.3,next.lon()-.3,20,now) : next.sample(now);
        } else {
            if(!pass.live(now) || update.fix==null || update.deviation) throw error(422,"A current GPS reading is required.");
            fix=update.fix;
            previous=last(session.id);
        }
        fix.validate(now);
        var stop=route.stream().min(Comparator.comparingDouble(s->Trace.distance(s.point(),fix.point()))).orElseThrow();
        int index=route.indexOf(stop)+1;
        var trace=Trace.evaluate(stop,fix,previous,route,zones.candidates(fix).contains(stop.code()),
                index<session.lastStop && Trace.distance(stop.point(),fix.point())<stop.radius(),session.skipCount,now);
        zones.log(trace,session.mode);
        boolean warning=trace.action().equals("REVIEW") || trace.action().equals("STEP_UP");
        boolean atStop=!warning && trace.overlap()>=.8 && trace.coverage()>=.5;
        int progress=atStop?Math.max(session.lastStop,index):session.lastStop;
        boolean reached=progress==route.size();
        String state=warning?"UNCERTAIN":reached?"ARRIVED":progress==route.size()-1?"NEXT_DESTINATION":"IN_JOURNEY";
        String message=warning?trace.reason():reached?"Destination reached. Tracking stopped.":null;
        int retry=trace.action().equals("ALLOW")?0:session.skipCount+1;
        db.sql("UPDATE journey SET state=?,last_stop=?,alert=?,skip_count=? WHERE id=?")
            .params(state,progress,message,retry,session.id).update();
        if(!demo && !reached) save(session,fix);
        if(reached) finish(pass,session,"ARRIVED");
        return view(pass,new Session(session.id,session.mode,state,progress,session.consentId,retry,message),trace);
    }

    private void finish(TicketAccess.Pass pass,Session session,String state) {
        db.sql("UPDATE journey SET ended_at=clock_timestamp(),state=? WHERE id=?").params(state,session.id).update();
        if(session.consentId!=null) {
            db.sql("UPDATE consent SET withdrawn_at=clock_timestamp() WHERE id=?").param(session.consentId).update();
            db.sql("DELETE FROM observation WHERE journey_id=?").param(session.id).update();
            // Location evidence cannot terminate a paid entitlement.
            db.sql("UPDATE ticket SET state='ACTIVE' WHERE id=? AND state='IN_JOURNEY'").param(pass.id()).update();
        }
    }

    @DeleteMapping("/{id}")
    public void end(Principal p,@PathVariable UUID ticket,@PathVariable UUID id) {
        var pass=tickets.owned(ticket,uid(p));
        var session=active(ticket);
        if(session!=null && session.id.equals(id)) finish(pass,session,"STOPPED");
    }

    @Scheduled(fixedDelay=30000)
    public void cleanup() {
        db.sql("""
            UPDATE ticket SET state='EXPIRED' WHERE valid_until<=clock_timestamp()
              AND state IN ('ISSUED','ACTIVE','IN_JOURNEY')
            """).update();
        db.sql("DELETE FROM observation WHERE delete_after<=now()").update();
        db.sql("DELETE FROM decision WHERE delete_after<=now()").update();
        db.sql("""
            DELETE FROM presentation p WHERE expires_at<now()-interval '1 day'
              AND NOT EXISTS (SELECT FROM inspection i WHERE i.nonce_digest=p.nonce_digest)
            """).update();
    }
}
