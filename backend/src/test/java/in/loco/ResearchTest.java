package in.loco;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static in.loco.Research.*;

class ResearchTest {
    @Test void missingSignalCannotImproveSupport() {
        var geo=new Signal(.6,.5,.9);
        var full=summarize(List.of(geo,new Signal(.4,1,.8)));
        var partial=summarize(List.of(geo,new Signal(.4,0,0)));
        assertEquals(.59,full.support(),1e-9);
        assertEquals(.27,partial.support(),1e-9);
        assertTrue(partial.confidence().getAsDouble()>full.confidence().getAsDouble());
    }

    @Test void absentEvidenceIsUnknown() {
        assertTrue(summarize(List.of(new Signal(1,0,0))).confidence().isEmpty());
        assertThrows(IllegalArgumentException.class,()->new Signal(1,Double.NaN,0));
    }

    @Test void preservesLongRideEvenWhenEmptySeatSortsFirst() {
        Map<String,List<Span>> seats=Map.of("A", List.of(), "B",List.of(new Span(1,2)));
        assertEquals("B", choose(seats,new Span(2,3),List.of(new Span(1,4))).orElseThrow());
    }

    @Test void noOverlappingSeat() {
        assertTrue(choose(Map.of("A",List.of(new Span(1,3))), new Span(2,4),List.of()).isEmpty());
    }
}
