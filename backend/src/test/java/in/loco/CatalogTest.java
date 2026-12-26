package in.loco;

import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CatalogTest {
    private final Catalog.Ride first = new Catalog.Ride(1,"Local","UNRESERVED","A","B",
        Instant.EPOCH,Instant.ofEpochSecond(600),"II",1000,1,2,1,null);

    private List<Catalog.Option> trips(int wait, long id) {
        var second = new Catalog.Ride(id,"Express","RESERVED","B","C",
            Instant.ofEpochSecond(600+wait),Instant.ofEpochSecond(9000),"CC",20000,1,2,1,24);
        return Catalog.plan(List.of(first,second),"A","C",Map.of("B",18));
    }

    @Test void connectionBoundaryAndFare() {
        var trip=trips(1080,2).getFirst();
        assertEquals(21000,trip.paise());
        assertEquals(150,trip.minutes());
        assertEquals(2,trip.legs().size());
    }

    @Test void rejectsInvalidConnections() {
        assertTrue(trips(1079,2).isEmpty());
        assertTrue(trips(1080,1).isEmpty());
        assertTrue(trips(7260,2).isEmpty());
    }

    @Test void directOnly() {
        assertEquals(1000,Catalog.plan(List.of(first),"A","B",Map.of()).getFirst().paise());
    }
}
