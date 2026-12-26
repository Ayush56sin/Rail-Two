package in.loco;

import java.security.Principal;
import java.time.*;
import java.time.format.*;
import java.util.*;
import java.util.regex.Pattern;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

/** Read-only intent router. Free text is never executable and is never stored. */
@RestController
@Profile("demo")
@RequestMapping("/api/v1/assist")
class Assist {
    private final Catalog catalog;
    private final JdbcClient db;
    private static final ZoneId IST=ZoneId.of("Asia/Kolkata");
    private static final Pattern DATE=Pattern.compile("\\b\\d{4}-\\d{2}-\\d{2}\\b");
    private static final Pattern PNR=Pattern.compile("\\bLC-[A-Z0-9]+\\b");
    private static final DateTimeFormatter TIME=DateTimeFormatter.ofPattern("HH:mm").withZone(IST);
    Assist(Catalog catalog,JdbcClient db){this.catalog=catalog;this.db=db;}

    record Query(@NotBlank @Size(max=240) String question) {}
    record Answer(String tool,String text,String from,String to,LocalDate date,UUID booking) {
        Answer(String tool,String text){this(tool,text,null,null,null,null);}
    }

    @PostMapping
    @Transactional(readOnly=true)
    public Answer answer(Principal p,@Valid @RequestBody Query request) {
        String q=request.question.strip().toUpperCase(Locale.ROOT);
        if(q.matches(".*\\b(CANCEL|CHANGE|PAY|BOOK|DELETE|BUY)\\b.*")&&!q.contains("HOW"))
            return new Answer("Help","I can look up your options. To make changes, open the planner or My bookings.");
        var pnr=PNR.matcher(q);
        if(pnr.find()) return booking(p,pnr.group());
        if(q.contains("QR")||q.contains("GUARDIAN")||q.contains("HOW")&&q.contains("CANCEL"))
            return new Answer("Ticket guide",q.contains("QR")?
                "Open My bookings, choose a confirmed leg and select Show dynamic QR. Codes refresh every 30 seconds. Before departure they are previews only.":
                q.contains("GUARDIAN")?"Open Journey Guardian on a confirmed ticket. Rehearse anytime, or start GPS during the travel window.":
                "Open My bookings, choose Cancel passengers and select the travellers on each future leg. Review the simulated refund before confirming.");
        if(q.matches(".*\\b(PNR|BOOKINGS?|REFUNDS?|TICKETS?|STATUS|JOURNEY)\\b.*")&&!q.contains(" TO "))
            return booking(p,null);
        var stations=catalog.stations();
        if(q.contains("STATIONS")&&!q.contains(" TO "))
            return new Answer("Station directory",String.join(" · ",stations.stream().map(s->s.name()+" ("+s.code()+")").toList()));
        var hits=new TreeMap<Integer,Catalog.Station>();
        for(var s:stations){
            String name=s.name().toUpperCase(Locale.ROOT).replace(" JUNCTION","").replace(" ROAD","");
            var m=Pattern.compile("\\b(?:"+Pattern.quote(s.code())+"|"+Pattern.quote(name)+")\\b").matcher(q);
            if(m.find()) hits.put(m.start(),s);
        }
        if(hits.size()==1){
            var s=hits.firstEntry().getValue();
            return new Answer("Station directory",s.name()+" ("+s.code()+") has a demo transfer allowance of "+s.transferMin()+" minutes. Add a second station to search trains.");
        }
        if(hits.size()!=2) return new Answer("Help","Try “Cheapest Borivali to Pune tomorrow”, “List stations”, “My latest booking” or “How do I show my QR?”");
        LocalDate date=LocalDate.now(IST).plusDays(q.contains("TOMORROW")?1:0);
        var explicit=DATE.matcher(q);
        if(explicit.find()) {
            try {date=LocalDate.parse(explicit.group());}
            catch(DateTimeParseException e){return new Answer("Timetable","Use a valid date in YYYY-MM-DD format.");}
        }
        if(date.isBefore(LocalDate.now(IST))||date.isAfter(LocalDate.now(IST).plusYears(1)))
            return new Answer("Timetable","Use a future date within the next year.");
        String from=hits.firstEntry().getValue().code(), to=hits.lastEntry().getValue().code();
        var choices=new ArrayList<>(catalog.trips(from,to,date));
        choices.removeIf(t->t.legs().stream().anyMatch(r->r.available()!=null&&r.available()==0));
        if(q.contains("DIRECT")) choices.removeIf(t->t.legs().size()!=1);
        boolean cheap=q.contains("CHEAP")||q.contains("FARE")||q.contains("LOWEST");
        if(cheap) choices.sort(Comparator.comparingLong(Catalog.Option::paise));
        if(choices.isEmpty())return new Answer("Timetable","No matching available service on "+date+". Try a different date or route.",from,to,date,null);
        var t=choices.getFirst();
        String itinerary=String.join(" • ",t.legs().stream().map(r->r.origin()+" → "+r.destination()+" · "+r.name()+
            " ("+r.travelClass()+") "+TIME.format(r.departure())+"–"+TIME.format(r.arrival())+
            (r.available()==null?" unreserved":" · "+r.available()+" seats")).toList());
        return new Answer("Timetable and inventory",(cheap?"Lowest fare":"Shortest duration")+" on "+date+" · ₹"+
            t.paise()/100.0+" per passenger · "+t.minutes()+" min · IST\n"+itinerary,from,to,date,null);
    }

    private Answer booking(Principal principal,String pnr) {
        if(principal==null) return new Answer("My bookings","Sign in to look up your bookings, refunds and PNRs.");
        var result=db.sql("""
            SELECT b.id,b.state,b.total,b.refunded,b.hold_until<=now() AS elapsed,
              (SELECT string_agg((l.terms->>'origin')||' → '||(l.terms->>'destination')||
                  coalesce(' · '||l.pnr,'')||coalesce(' · '||t.state,'')||
                  coalesce(' · Guardian '||j.state,''), ' / ' ORDER BY l.position)
               FROM leg l LEFT JOIN ticket t ON t.leg_id=l.id
               LEFT JOIN journey j ON j.ticket_id=t.id AND j.ended_at IS NULL
               WHERE l.booking_id=b.id) AS route
            FROM booking b WHERE owner_id=? AND (?='' OR EXISTS
              (SELECT 1 FROM leg WHERE booking_id=b.id AND pnr=?))
            ORDER BY b.created_at DESC LIMIT 1
            """).params(Identity.uid(principal),pnr==null?"":pnr,pnr==null?"":pnr).query((rs,n)->{
                String state=rs.getString("state");
                if(state.equals("HELD")&&rs.getBoolean("elapsed"))state="EXPIRED";
                return new Answer("My bookings",state.replace('_',' ')+" · ₹"+rs.getLong("total")/100.0+
                    " order total · ₹"+rs.getLong("refunded")/100.0+" refunded\n"+rs.getString("route"),
                    null,null,null,rs.getObject("id",UUID.class));
            }).optional();
        return result.orElseGet(()->new Answer("My bookings","No matching booking in your account."));
    }
}
