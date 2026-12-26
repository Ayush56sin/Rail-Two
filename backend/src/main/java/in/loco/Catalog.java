package in.loco;

import java.time.*;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1")
class Catalog {
    private final JdbcClient db;
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    Catalog(JdbcClient db) { this.db = db; }

    record Station(String code, String name, int transferMin, double lat, double lon) {}
    record Ride(long runId, String name, String product, String origin, String destination,
                Instant departure, Instant arrival, String travelClass, long paise,
                int board, int alight, long policyId, Integer available) {}
    record Option(List<Ride> legs, long paise, long minutes) {
        Option(List<Ride> legs) {
            this(legs, legs.stream().mapToLong(Ride::paise).sum(),
                Duration.between(legs.getFirst().departure(), legs.getLast().arrival()).toMinutes());
        }
    }

    @GetMapping("/stations")
    List<Station> stations() {
        return db.sql("SELECT code,name,transfer_min,lat,lon FROM station ORDER BY name").query(Station.class).list();
    }

    @GetMapping("/trips")
    List<Option> trips(@RequestParam String from, @RequestParam String to, @RequestParam LocalDate date) {
        var transfer = new HashMap<String,Integer>();
        stations().forEach(s -> transfer.put(s.code(), s.transferMin()));
        if (from.equals(to) || !transfer.containsKey(from) || !transfer.containsKey(to)
                || date.isBefore(LocalDate.now(IST))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose two different stations and a current or future date");
        }
        var rides = db.sql("""
            SELECT DISTINCT ON (r.id,a.seq,b.seq,f.class_code)
              r.id AS run_id,s.name,s.product,a.station AS origin,b.station AS destination,
              a.departure,b.arrival,f.class_code AS travel_class,f.paise,
              f.board,f.alight,p.id AS policy_id,
              CASE WHEN s.product='RESERVED' THEN (
                SELECT count(*)::int FROM seat st WHERE st.run_id=r.id AND st.class_code=f.class_code
                AND st.quota='GENERAL' AND st.capacity=1 AND NOT EXISTS (
                  SELECT 1 FROM allocation x JOIN leg l ON l.id=x.leg_id JOIN booking k ON k.id=l.booking_id
                  WHERE x.run_id=st.run_id AND x.coach=st.coach AND x.label=st.label
                  AND x.board<f.alight AND x.alight>f.board
                  AND (x.state='CONFIRMED' OR (x.state='HELD' AND k.hold_until>now()))
                )
              ) END AS available
            FROM fare f JOIN policy p ON p.id=f.policy_id
            JOIN run r ON r.id=f.run_id JOIN service s ON s.code=r.service
            JOIN stop a ON a.run_id=r.id AND a.seq=f.board
            JOIN stop b ON b.run_id=r.id AND b.seq=f.alight
            WHERE r.status='OPEN' AND p.valid_from<=now() AND a.departure>now()
              AND a.departure>=:start AND a.departure<:end
              AND (a.station=:origin OR b.station=:dest)
            ORDER BY r.id,a.seq,b.seq,f.class_code,p.valid_from DESC,p.id DESC
            """).param("origin", from).param("dest", to)
            .param("start", date.atStartOfDay(IST).toOffsetDateTime())
            .param("end", date.plusDays(1).atStartOfDay(IST).toOffsetDateTime())
            .query(Ride.class).list();
        return plan(rides, from, to, transfer);
    }

    static List<Option> plan(List<Ride> rides, String from, String to, Map<String,Integer> transfer) {
        var results = new ArrayList<Option>();
        for (var a : rides) {
            if (!a.origin().equals(from)) continue;
            if (a.destination().equals(to)) {
                results.add(new Option(List.of(a)));
                continue;
            }
            for (var b : rides) {
                if (a.runId()==b.runId() || !a.destination().equals(b.origin()) || !b.destination().equals(to)) continue;
                long wait = Duration.between(a.arrival(), b.departure()).toMinutes();
                if (wait >= transfer.get(b.origin()) && wait <= 120) results.add(new Option(List.of(a,b)));
            }
        }
        results.sort(Comparator.comparingLong(Option::minutes).thenComparingLong(Option::paise));
        return results;
    }
}
