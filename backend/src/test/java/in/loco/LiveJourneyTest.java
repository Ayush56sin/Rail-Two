package in.loco;

import java.security.Principal;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.support.DependencyInjectionTestExecutionListener;
import org.springframework.test.context.transaction.TransactionalTestExecutionListener;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("demo")
@TestExecutionListeners({DependencyInjectionTestExecutionListener.class,TransactionalTestExecutionListener.class})
@EnabledIfEnvironmentVariable(named="LOCO_TEST_DB",matches="true")
@Transactional
class LiveJourneyTest {
    @Autowired JdbcClient db;
    @Autowired Identity identity;
    @Autowired Catalog catalog;
    @Autowired Checkout checkout;
    @Autowired TicketAccess tickets;
    @Autowired Presentations codes;
    @Autowired Guardian guardian;

    Principal user() {
        Long id=db.sql("INSERT INTO account(phone_digest,phone_cipher) VALUES(gen_random_uuid()::text,'fixture') RETURNING id")
                .query(Long.class).single();
        return id::toString;
    }
    @Test void liveWindowWithAssignedExaminer() {
        var owner=user();
        var staff=user();
        var day=LocalDate.now(ZoneId.of("Asia/Kolkata")).plusDays(1);
        var ride=catalog.trips("BVI","DDR",day).getFirst().legs().getFirst();
        var person=identity.create(owner,new Identity.ProfileData("Demo",20,"ANY",""));
        var request=new Checkout.Request(day,"BVI","DDR",List.of(Checkout.Choice.of(ride)),List.of(person.id()),ride.paise());
        var hold=checkout.hold(owner,UUID.randomUUID(),request);
        var ticket=checkout.pay(owner,hold.order().id(),true).legs().getFirst().ticket();
        db.sql("INSERT INTO account_role VALUES(?,'EXAMINER')").param(Identity.uid(staff)).update();
        db.sql("INSERT INTO duty VALUES(?,?)").params(Identity.uid(staff),ride.runId()).update();
        assertFalse(codes.duties(staff).isEmpty());
        assertTrue(codes.duties(owner).isEmpty());
        var issued=codes.issue(owner,ticket);
        assertTrue(issued.preview());
        db.sql("UPDATE ticket SET valid_from=clock_timestamp()-interval '1 minute' WHERE id=?").param(ticket).update();
        var current=codes.issue(owner,ticket);
        assertFalse(current.preview());
        var scan=new Presentations.Scan(current.token(),ticket,ride.runId(),ride.travelClass());
        assertEquals("ACCEPTED",codes.inspect(staff,scan,false).result());
        var live=guardian.start(owner,ticket,new Guardian.Start(false,true));
        var id=live.session().id();
        var route=tickets.route(tickets.owned(ticket,Identity.uid(owner)));
        var reading=route.getFirst().sample(tickets.now().minusSeconds(10));
        try {
            var initial=guardian.observe(owner,ticket,new Guardian.Update(id,reading,false));
            assertEquals(1,initial.session().lastStop());
            assertEquals(1,count(id));
            var improbable=route.getLast().sample(tickets.now());
            var alert=guardian.observe(owner,ticket,new Guardian.Update(id,improbable,false));
            assertEquals("UNCERTAIN",alert.session().state());
            assertEquals(1,count(id));
        } catch(Exception e) { throw new AssertionError(e); }
        guardian.end(owner,ticket,id);
        assertEquals(0,count(id));
        assertEquals("ACTIVE",tickets.owned(ticket,Identity.uid(owner)).state());
        var expiring=codes.issue(owner,ticket);
        db.sql("UPDATE presentation SET expires_at=now()-interval '1 minute' WHERE ticket_id=?").param(ticket).update();
        assertThrows(ResponseStatusException.class,()->codes.inspect(staff,new Presentations.Scan(
            expiring.token(),ticket,ride.runId(),ride.travelClass()),false));
    }

    int count(UUID journey) {
        return db.sql("SELECT count(*) FROM observation WHERE journey_id=?").param(journey).query(Integer.class).single();
    }
}
