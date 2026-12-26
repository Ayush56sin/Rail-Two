package in.loco;

import com.google.common.geometry.*;
import java.time.*;
import java.util.*;
import jakarta.validation.constraints.*;
import static java.lang.Math.*;
import static in.loco.Identity.error;

final class Trace {
    private Trace() {}
    static final double EARTH=6371008.8;
    static final int LEVEL=15;
    record Stop(String code,String name,double lat,double lon,int radius,Instant arrival,int seq) {
        S2LatLng point(){ return S2LatLng.fromDegrees(lat,lon); }
        Fix sample(Instant at){ return new Fix(lat,lon,15,at); }
    }
    record Fix(@DecimalMin("-90") @DecimalMax("90") double lat,
               @DecimalMin("-180") @DecimalMax("180") double lon,
               @Positive @Max(100000) double accuracy,@NotNull Instant time) {
        S2LatLng point(){ return S2LatLng.fromDegrees(lat,lon); }
        void validate(Instant now) {
            if(time==null || time.isBefore(now.minusSeconds(90)) || time.isAfter(now.plusSeconds(10))
                || !point().isValid() || !(accuracy>0 && accuracy<=100000))
                throw error(422,"Location unavailable or stale. Take a fresh reading.");
        }
    }
    record Result(String station,String cell,long metres,int radius,double overlap,
                  double coverage,double support,String action,String reason,int sampleSeconds) {}

    static Set<String> cells(S2LatLng center,double metres) {
        var region=S2Cap.fromAxisAngle(center.toPoint(),S1Angle.radians(metres/EARTH));
        var covering=new ArrayList<S2CellId>();
        S2RegionCoverer.builder().setMinLevel(LEVEL).setMaxLevel(LEVEL).build().getCovering(region,covering);
        Set<String> tokens=new HashSet<>();
        covering.forEach(cell->tokens.add(cell.toToken()));
        return tokens;
    }

    static double distance(S2LatLng a,S2LatLng b) {
        return a.getDistance(b).radians()*EARTH;
    }

    // Fraction of a horizontal uncertainty disc inside a circular demo zone.
    static double overlap(double d,double r,double zone) {
        if(d>=r+zone) return 0;
        if(d<=abs(zone-r)) return min(1,zone*zone/(r*r));
        double a=acos(clamp((d*d+r*r-zone*zone)/(2*d*r),-1,1));
        double b=acos(clamp((d*d+zone*zone-r*r)/(2*d*zone),-1,1));
        return clamp((r*r*(a-sin(a)*cos(a))+zone*zone*(b-sin(b)*cos(b)))/(PI*r*r),0,1);
    }

    static double corridor(List<Stop> stops,Fix fix) {
        double best=Double.POSITIVE_INFINITY;
        for(int i=1;i<stops.size();i++) {
            double metres=S2EdgeUtil.getDistance(fix.point().toPoint(),
                stops.get(i-1).point().toPoint(),stops.get(i).point().toPoint()).radians()*EARTH;
            best=min(best,metres);
        }
        return best;
    }

    static Result evaluate(Stop target, Fix fix, Fix previous, List<Stop> route,
                           boolean candidate, boolean reversed, int retries, Instant now) {
        fix.validate(now);
        boolean journey=!route.isEmpty();
        double radius=max(5,fix.accuracy);
        double d=distance(target.point(),fix.point());
        double inside=candidate ? overlap(d,radius,target.radius) : 0;
        double reliability=radius>500?0:min(1,80/radius)*exp(-max(0,Duration.between(fix.time,now).toSeconds())/120.0);
        double offset=journey?corridor(route,fix):0;
        double alignment=exp(-max(0,offset-radius-500)/1500);
        double speed=0;
        if(previous!=null) {
            long elapsed=Duration.between(previous.time,fix.time).toMillis();
            if(elapsed<=0) throw error(409,"Reading out of order. Wait for a fresh location.");
            speed=max(0,distance(previous.point(),fix.point())-radius-previous.accuracy)*1000/elapsed;
        }
        var signals=new ArrayList<Research.Signal>();
        if(!journey) signals.add(new Research.Signal(1,reliability,inside));
        else {
            // Between stations, remaining on the route matters more than being inside a station.
            signals.add(new Research.Signal(.65,reliability,reversed?0:alignment));
            signals.add(new Research.Signal(.35,previous==null?0:reliability,clamp((90-speed)/30,0,1)));
        }
        var evidence=Research.summarize(signals);
        String reason,action;
        int interval=15;
        if(reliability<.5) {
            reason="Location accuracy is too low. Use manual verification if needed.";
            action=retries==0?"RECHECK":"STEP_UP";
        } else if(speed>90 || reversed || (journey && alignment<.25)) {
            reason=speed>90?"Unexpected movement speed.":reversed?"Earlier station detected. Check direction.":"Away from the estimated rail corridor.";
            action="REVIEW";
        } else if(!journey && inside<.8) {
            reason=inside==0?"Outside the demo boarding zone.":"Location overlaps the station boundary.";
            action=retries==0?"RECHECK":"STEP_UP";
        } else if(journey && previous==null) {
            reason="First reading received. Waiting for movement evidence.";
            action="RECHECK";
        } else if(evidence.support()<.65) {
            reason="Limited movement or location evidence.";
            action=retries==0?"RECHECK":"STEP_UP";
        } else {
            action="ALLOW";
            reason=journey?"Movement is consistent with the route.":"Inside the demo station zone.";
            interval=d<1000?15:45;
        }
        if(!action.equals("ALLOW")) interval=5;
        return new Result(target.code,S2CellId.fromLatLng(fix.point()).parent(LEVEL).toToken(),
            round(d),target.radius,inside,evidence.coverage(),evidence.support(),action,reason,interval);
    }
}
