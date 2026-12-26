package in.loco;

import java.time.Instant;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import static in.loco.Identity.error;

@Service
@Profile("demo")
class TicketAccess {
    private final JdbcClient db;
    TicketAccess(JdbcClient db){this.db=db;}

    record Pass(UUID id,long ownerId,long runId,int board,int alight,String travelClass,
                String state,Instant validFrom,Instant validUntil,int riders) {
        boolean live(Instant now){ return !now.isBefore(validFrom) && now.isBefore(validUntil); }
        void valid(Instant now) {
            if(!Set.of("ISSUED","ACTIVE","IN_JOURNEY").contains(state) || !now.isBefore(validUntil) || riders<1)
                throw error(410,"Ticket cancelled, expired or completed.");
        }
    }

    Instant now(){return db.sql("SELECT clock_timestamp()").query((r,i)->r.getTimestamp(1).toInstant()).single();}

    Pass owned(UUID id,long owner){
        Pass ticket=lock(id);
        if(ticket.ownerId!=owner) throw error(404,"Ticket unavailable.");
        return ticket;
    }

    Pass lock(UUID id) {
        // Match the checkout cancellation lock order.
        db.sql("""
            SELECT b.id FROM ticket t JOIN leg l ON l.id=t.leg_id JOIN booking b ON b.id=l.booking_id
            WHERE t.id=? FOR UPDATE OF b
            """).param(id).query(UUID.class).optional().orElseThrow(()->error(404,"Ticket unavailable."));
        return db.sql("""
            SELECT t.id,b.owner_id,l.run_id,l.board,l.alight,l.class_code AS travel_class,t.state,t.valid_from,t.valid_until,
             (SELECT count(*)::int FROM entitlement e WHERE e.leg_id=l.id AND e.state='CONFIRMED') AS riders
            FROM ticket t JOIN leg l ON t.leg_id=l.id JOIN booking b ON b.id=l.booking_id
            JOIN run r ON r.id=l.run_id WHERE t.id=? AND r.status<>'CANCELLED' FOR UPDATE OF t
            """).param(id).query(Pass.class).optional().orElseThrow(()->error(410,"Service cancelled."));
    }

    List<Trace.Stop> route(Pass pass) {
        return db.sql("""
            SELECT s.code,s.name,s.lat,s.lon,s.demo_radius AS radius,x.arrival,x.seq
            FROM stop x JOIN station s ON x.station=s.code WHERE x.run_id=? AND x.seq BETWEEN ? AND ? ORDER BY x.seq
            """).params(pass.runId,pass.board,pass.alight).query(Trace.Stop.class).list();
    }
}
