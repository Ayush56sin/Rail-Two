package in.loco;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.security.Principal;
import java.time.*;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import static in.loco.Identity.*;

@RestController
@RequestMapping("/api/v1/bookings")
@Profile("demo")
@Transactional
class Checkout {
    private final JdbcClient db;
    private final Catalog catalog;
    private final Identity identity;
    private final ObjectMapper json;
    private final SecurityLab lab;

    Checkout(JdbcClient db,Catalog catalog,Identity identity,ObjectMapper json,SecurityLab lab) {
        this.db=db; this.catalog=catalog; this.identity=identity; this.json=json; this.lab=lab;
    }

    record Choice(long runId,int board,int alight,@NotBlank String travelClass) {
        static Choice of(Catalog.Ride r) { return new Choice(r.runId(),r.board(),r.alight(),r.travelClass()); }
    }
    record Request(@NotNull LocalDate date,@NotBlank String from,@NotBlank String to,
                   @NotNull @Size(min=1,max=2) List<@NotNull @Valid Choice> legs,
                   @NotNull @Size(min=1,max=6) List<@NotNull UUID> passengers,long total) {}
    record Order(UUID id,String state,Instant holdUntil,long total,long refunded,Instant createdAt) {}
    record Seat(String coach,String label) {}
    record RiderView(UUID id,int number,String name,String state,String seat) {}
    record LegView(Catalog.Ride ride,String pnr,UUID ticket,List<RiderView> riders) {}
    record Summary(Order order,List<LegView> legs,Instant serverTime) {}

    private String encode(Object value) {
        try { return json.writeValueAsString(value); }
        catch(Exception e) { throw new IllegalStateException(e); }
    }
    private Catalog.Ride ride(String value) {
        try { return json.readValue(value,Catalog.Ride.class); }
        catch(Exception e) { throw new IllegalStateException(e); }
    }
    private void audit(long owner,UUID id,String action) {
        db.sql("INSERT INTO audit_event(actor,entity,ref,action,details) VALUES(?,'BOOKING',?,?,'{}')")
            .params(owner,id.toString(),action).update();
    }

    private Order owned(long owner,UUID id) {
        return db.sql("""
            SELECT id,state,hold_until,total,refunded,created_at FROM booking
            WHERE id=? AND owner_id=? FOR UPDATE
            """).params(id,owner).query(Order.class).optional().orElseThrow(()->error(404,"Booking not found."));
    }

    @Scheduled(fixedDelay=15000)
    public void expire() {
        var ids=db.sql("""
            SELECT id FROM booking WHERE state='HELD' AND hold_until<=clock_timestamp()
            ORDER BY id FOR UPDATE SKIP LOCKED
            """).query(UUID.class).list();
        for(UUID id:ids) release(id,"EXPIRED");
    }

    private void release(UUID id,String state) {
        db.sql("UPDATE allocation SET state='RELEASED' WHERE leg_id IN (SELECT id FROM leg WHERE booking_id=?) AND state='HELD'")
                .param(id).update();
        db.sql("UPDATE entitlement SET state='CANCELLED' WHERE leg_id IN (SELECT id FROM leg WHERE booking_id=?)")
                .param(id).update();
        long owner=db.sql("UPDATE booking SET state=? WHERE id=? AND state='HELD' RETURNING owner_id")
                .params(state,id).query(Long.class).single();
        audit(owner,id,state);
    }

    @PostMapping
    public Summary hold(Principal principal,@RequestHeader("Idempotency-Key") UUID key,
                        @Valid @RequestBody Request request) {
        long owner=uid(principal);
        if(new HashSet<>(request.passengers).size()!=request.passengers.size())
            throw error(400,"Select each passenger once.");
        String hash=digest(encode(request));
        db.sql("SELECT id FROM account WHERE id=? FOR UPDATE").param(owner).query(Long.class).single();
        var previous=db.sql("SELECT id,request_hash FROM booking WHERE owner_id=? AND request_key=?")
                .params(owner,key.toString()).query().listOfRows();
        if(!previous.isEmpty()) {
            if(!previous.getFirst().get("request_hash").equals(hash)) throw error(409,"Request key already used.");
            return details(owner,(UUID)previous.getFirst().get("id"));
        }
        for(long run:request.legs.stream().mapToLong(Choice::runId).distinct().sorted().toArray()) {
            if(db.sql("SELECT id FROM run WHERE id=? AND status='OPEN' FOR UPDATE").param(run)
                    .query(Long.class).optional().isEmpty()) throw error(409,"Service unavailable.");
        }
        expire();
        var option=catalog.trips(request.from,request.to,request.date).stream()
            .filter(o -> o.legs().stream().map(Choice::of).toList().equals(request.legs))
            .findFirst().orElseThrow(()->error(409,"Journey unavailable. Search again."));
        long total=Math.multiplyExact(option.paise(),request.passengers.size());
        if(total!=request.total) throw error(409,"The fare changed. Search again.");
        var riders=request.passengers.stream().map(id -> db.sql(
            "SELECT profile_cipher FROM passenger WHERE id=? AND owner_id=? FOR SHARE")
            .params(id,owner).query((rs,n)->rs.getBytes(1)).optional()
            .orElseThrow(()->error(404,"Passenger unavailable."))).toList();
        var cutoff=option.legs().getFirst().departure().atOffset(ZoneOffset.UTC);
        UUID quote=db.sql("""
            INSERT INTO quote(owner_id,snapshot,paise,expires_at)
            VALUES(?,?::jsonb,?,least(clock_timestamp()+interval '5 minutes',?)) RETURNING id
            """).params(owner,encode(option),total,cutoff).query(UUID.class).single();
        UUID id=db.sql("""
            INSERT INTO booking(owner_id,quote_id,request_key,request_hash,state,hold_until,total)
            SELECT owner_id,id,?,?,'HELD',expires_at,paise FROM quote WHERE id=? AND expires_at>clock_timestamp()
            RETURNING id
            """).params(key.toString(),hash,quote).query(UUID.class).optional()
                .orElseThrow(()->error(409,"Departure has passed."));
        int seq=0;
        for(var leg:option.legs()) allocate(id,++seq,leg,riders);
        audit(owner,id,"HELD");
        lab.assess(owner,riders.size());
        return details(owner,id);
    }

    private void allocate(UUID id,int position,Catalog.Ride r,List<byte[]> riders) {
        UUID leg=db.sql("""
            INSERT INTO leg(booking_id,position,product,run_id,board,alight,class_code,terms,paise,departure,arrival)
            VALUES(?,?,?,?,?,?,?,?::jsonb,?,?,?) RETURNING id
            """).params(id,position,r.product(),r.runId(),r.board(),r.alight(),r.travelClass(),encode(r),
            r.paise()*riders.size(),r.departure().atOffset(ZoneOffset.UTC),r.arrival().atOffset(ZoneOffset.UTC))
            .query(UUID.class).single();
        List<Seat> seats=new ArrayList<>();
        if(r.product().equals("RESERVED")) {
            seats.addAll(db.sql("""
                SELECT s.coach,s.label FROM seat s WHERE run_id=? AND class_code=? AND quota='GENERAL'
                AND capacity=1 AND NOT EXISTS (SELECT 1 FROM allocation a WHERE a.run_id=s.run_id
                  AND a.coach=s.coach AND a.label=s.label AND a.board<? AND a.alight>?
                  AND a.state IN ('HELD','CONFIRMED')) ORDER BY s.coach,s.label::int
                """).params(r.runId(),r.travelClass(),r.alight(),r.board()).query(Seat.class).list());
            if(seats.size()<riders.size()) throw error(409,"Not enough seats together on this service. Refresh availability.");
        }
        int i=0;
        for(byte[] snapshot:riders) {
            UUID entitlement=db.sql("""
                INSERT INTO entitlement(leg_id,rider_no,rider_cipher,state) VALUES(?,?,?,'PENDING') RETURNING id
                """).params(leg,++i,snapshot).query(UUID.class).single();
            if(!seats.isEmpty()) {
                String preference=identity.decode(snapshot).preference();
                // Demo layout is two seats per side, numbered 1–4 across.
                Seat seat=seats.stream().filter(s -> {
                    int col=Integer.parseInt(s.label)%4;
                    return preference.equals("ANY") || (preference.equals("WINDOW") == (col==1 || col==0));
                }).findFirst().orElse(seats.getFirst());
                seats.remove(seat);
                db.sql("""
                    INSERT INTO allocation(entitlement_id,leg_id,run_id,coach,label,board,alight,state,strategy)
                    VALUES(?,?,?,?,?,?,?,'HELD','preference-first')
                    """).params(entitlement,leg,r.runId(),seat.coach,seat.label,r.board(),r.alight()).update();
            }
        }
    }

    @GetMapping
    public List<Summary> history(Principal p) {
        long owner=uid(p);
        var ids=db.sql("SELECT id FROM booking WHERE owner_id=? ORDER BY created_at DESC LIMIT 100")
                .param(owner).query(UUID.class).list();
        return ids.stream().map(id->details(owner,id)).toList();
    }

    @GetMapping("/{id}")
    public Summary get(Principal p,@PathVariable UUID id) { return details(uid(p),id); }

    private Summary details(long owner,UUID id) {
        Order order=owned(owner,id);
        Instant now=db.sql("SELECT clock_timestamp()").query((rs,n)->rs.getTimestamp(1).toInstant()).single();
        if(order.state.equals("HELD") && !order.holdUntil.isAfter(now)) {
            release(id,"EXPIRED");
            order=owned(owner,id);
        }
        var legs=db.sql("""
            SELECT l.id,l.terms::text,l.pnr,t.id FROM leg l LEFT JOIN ticket t ON l.id=t.leg_id
            WHERE l.booking_id=? ORDER BY l.position
            """).param(id).query((rs,n)-> {
                var riders=db.sql("""
                    SELECT e.id,e.rider_no,e.rider_cipher,e.state,a.coach||' / '||a.label
                    FROM entitlement e LEFT JOIN allocation a ON a.entitlement_id=e.id AND a.state<>'RELEASED'
                    WHERE e.leg_id=? ORDER BY e.rider_no
                    """).param(rs.getObject(1,UUID.class)).query((row,index)->new RiderView(
                        row.getObject(1,UUID.class),row.getInt(2),identity.decode(row.getBytes(3)).name(),
                        row.getString(4),row.getString(5))).list();
                return new LegView(ride(rs.getString(2)),rs.getString(3),rs.getObject(4,UUID.class),riders);
            }).list();
        return new Summary(order,legs,now);
    }

    @PostMapping("/{id}/pay")
    public Summary pay(Principal p,@PathVariable UUID id,@RequestParam boolean success) {
        long owner=uid(p);
        Order order=owned(owner,id);
        // This in-process sandbox has exactly one payment attempt per order.
        if(!order.state.equals("HELD")) return details(owner,id);
        if(db.sql("SELECT hold_until<=clock_timestamp() FROM booking WHERE id=?").param(id).query(Boolean.class).single()) {
            release(id,"EXPIRED");
            return details(owner,id);
        }
        String result=success?"CAPTURED":"FAILED";
        UUID payment=db.sql("""
            INSERT INTO payment(booking_id,provider_ref,paise,currency,state)
            VALUES(?,?,?,'INR',?) RETURNING id
            """).params(id,"demo-"+id,order.total,result).query(UUID.class).single();
        db.sql("INSERT INTO payment_event(provider,event_id,payment_id,payload_hash,result) VALUES('demo',?,?,?,?)")
                .params(id.toString(),payment,digest(id+result),result).update();
        if(!success) {
            release(id,"FAILED");
            return details(owner,id);
        }
        db.sql("UPDATE booking SET state='CONFIRMED' WHERE id=?").param(id).update();
        db.sql("UPDATE allocation SET state='CONFIRMED' WHERE leg_id IN (SELECT id FROM leg WHERE booking_id=?) AND state='HELD'")
                .param(id).update();
        db.sql("UPDATE entitlement SET state='CONFIRMED' WHERE leg_id IN (SELECT id FROM leg WHERE booking_id=?)")
                .param(id).update();
        db.sql("UPDATE leg SET pnr='LC-'||upper(left(replace(id::text,'-',''),14)) WHERE booking_id=? AND product='RESERVED'")
                .param(id).update();
        db.sql("""
            INSERT INTO ticket(leg_id,valid_from,valid_until,state)
            SELECT id,departure,arrival,'ISSUED' FROM leg WHERE booking_id=?
            """).param(id).update();
        audit(owner,id,"CONFIRMED");
        return details(owner,id);
    }

    @PostMapping("/{id}/cancel")
    public Summary cancel(Principal p,@PathVariable UUID id,@RequestBody List<UUID> selected) {
        long owner=uid(p);
        var order=owned(owner,id);
        if(order.state.equals("HELD")) {
            if(!selected.isEmpty()) throw error(409,"Release the entire hold.");
            release(id,"CANCELLED");
            return details(owner,id);
        }
        if(order.state.equals("CANCELLED")) return details(owner,id);
        if(!Set.of("CONFIRMED","PART_CANCELLED").contains(order.state) || selected.isEmpty())
            throw error(409,"Select confirmed passengers.");
        var items=new LinkedHashMap<UUID,Long>();
        for(var leg:details(owner,id).legs) for(var rider:leg.riders) {
            if(selected.contains(rider.id) && rider.state.equals("CONFIRMED")) {
                if(!leg.ride.departure().isAfter(Instant.now())) throw error(409,"Departure has passed.");
                items.put(rider.id,leg.ride.paise());
            }
        }
        if(items.isEmpty()) return details(owner,id);
        if(items.size()!=selected.size()) throw error(409,"Passenger selection changed. Refresh the booking.");
        long amount=items.values().stream().mapToLong(Long::longValue).sum();
        UUID refund=db.sql("""
            INSERT INTO refund(payment_id,request_key,paise,state)
            SELECT id,?,?,'SUCCEEDED' FROM payment WHERE booking_id=? AND state='CAPTURED' RETURNING id
            """).params(digest(items.keySet().toString()),amount,id).query(UUID.class).single();
        items.forEach((item,price)->{
            db.sql("""
                UPDATE presentation SET revoked_at=clock_timestamp() WHERE revoked_at IS NULL
                AND ticket_id IN (SELECT t.id FROM ticket t JOIN entitlement e ON t.leg_id=e.leg_id WHERE e.id=?)
                """).param(item).update();
            db.sql("INSERT INTO refund_item VALUES(?,?,?)").params(refund,item,price).update();
            db.sql("UPDATE entitlement SET state='CANCELLED' WHERE id=?").param(item).update();
            db.sql("UPDATE allocation SET state='RELEASED' WHERE entitlement_id=?").param(item).update();
        });
        db.sql("""
            UPDATE ticket t SET state='CANCELLED' WHERE leg_id IN (SELECT id FROM leg WHERE booking_id=?)
            AND NOT EXISTS(SELECT 1 FROM entitlement e WHERE e.leg_id=t.leg_id AND e.state='CONFIRMED')
            """).param(id).update();
        boolean all=order.refunded+amount==order.total;
        String state=all?"CANCELLED":"PART_CANCELLED";
        if(all) db.sql("UPDATE payment SET state='REFUNDED' WHERE booking_id=?").param(id).update();
        db.sql("UPDATE booking SET state=?,refunded=refunded+? WHERE id=?").params(state,amount,id).update();
        audit(owner,id,state);
        return details(owner,id);
    }
}
