package in.loco;

import java.util.*;
import jakarta.validation.constraints.*;
import org.springframework.stereotype.Component;
import static java.lang.Math.*;

/** Regularized logistic regression. Simulated labels never come from the served decision rule. */
@Component
class FraudModel {
    static final String VERSION="booking-lr-2";
    static final int TRAIN=4800, VALIDATION=1600, TEST=1200;
    private final double review;
    private static final String[] NAMES={"Bookings in 15 min","Declines in 24 h","Cancellations in 24 h","Sign-ins in 24 h","Passengers"};
    record Features(@Min(0) @Max(30) int attempts,@Min(0) @Max(30) int declines,
                    @Min(0) @Max(30) int cancellations,@Min(0) @Max(30) int logins,
                    @Min(1) @Max(6) int passengers) {
        double[] vector(){
            return new double[]{1,min(1,attempts/8.),min(1,declines/5.),min(1,cancellations/5.),
                    min(1,logins/6.),(passengers-1)/5.};
        }
    }
    record Factor(String name,double contribution) {}
    record Prediction(double score,String action,List<Factor> factors) {}
    record Metrics(int tp,int fp,int tn,int fn,double precision,double recall,double f1,double falseAlarm) {}
    record Report(String version,int training,int validation,int testing,double auc,double threshold,
                  double activeThreshold,Metrics model,Metrics baseline) {}
    private record Sample(double[] x,boolean fraud,boolean rule) {}
    private record Point(double score,boolean fraud,boolean rule) {}
    private final double[] weights=new double[6];
    private final List<Point> test;
    private final double auc;

    FraudModel(){
        var training=generate(TRAIN,42917);
        for(int epoch=0;epoch<350;epoch++){
            double[] gradient=new double[weights.length];
            for(var s:training){
                double residual=score(s.x)-(s.fraud?1:0);
                for(int i=0;i<weights.length;i++) gradient[i]+=residual*s.x[i];
            }
            for(int i=0;i<weights.length;i++)
                weights[i]-=.8*(gradient[i]/TRAIN+(i==0?0:.002*weights[i]));
        }
        var validation=points(VALIDATION,702013);
        double best=-1, chosen=.99;
        for(int i=1;i<=99;i++){
            var m=metrics(validation,i/100.,false);
            if(m.falseAlarm()<=.05 && m.f1()>best){
                best=m.f1();
                chosen=i/100.;
            }
        }
        review=chosen;
        test=points(TEST,952401);
        double wins=0,pairs=0;
        for(var a:test) if(a.fraud) for(var b:test) if(!b.fraud){
            wins+=a.score>b.score?1:a.score==b.score?.5:0;
            pairs++;
        }
        auc=wins/pairs;
    }

    private List<Point> points(int size,int seed) {
        return generate(size,seed).stream().map(s->new Point(score(s.x),s.fraud,s.rule)).toList();
    }

    double threshold(){return review;}

    private static int count(Random r,double mean){
        double product=1,limit=exp(-mean);
        int n=0;
        do {n++;product*=r.nextDouble();} while(product>limit);
        return min(30,n-1);
    }

    // Independent synthetic sessions include busy families and low-frequency abuse.
    private static List<Sample> generate(int size,long seed){
        Random r=new Random(seed);
        List<Sample> rows=new ArrayList<>(size);
        for(int i=0;i<size;i++){
            boolean fraud=r.nextDouble()<.16;
            boolean busy=r.nextDouble()<(fraud?.74:.11);
            int attempts=count(r,1+(busy?4:0)+(fraud?1.5:0));
            int declined=count(r,(busy?.9:.15)+(fraud?1.35:0));
            int cancelled=count(r,(busy?1.1:.22)+(fraud?.7:0));
            int logins=1+count(r,(busy?1.4:.23)+(fraud?.8:0));
            int sizeOfParty=1+r.nextInt(busy?6:3);
            var f=new Features(attempts,declined,cancelled,logins,sizeOfParty);
            rows.add(new Sample(f.vector(),fraud,attempts>=6||declined>=3));
        }
        return rows;
    }

    private double score(double[] x){
        double z=0;
        for(int i=0;i<weights.length;i++) z+=weights[i]*x[i];
        return 1/(1+exp(-z));
    }

    Prediction predict(Features f,double threshold){
        var x=f.vector();
        var factors=new ArrayList<Factor>();
        for(int i=1;i<x.length;i++) factors.add(new Factor(NAMES[i-1],weights[i]*x[i]));
        factors.sort(Comparator.comparingDouble((Factor v)->abs(v.contribution)).reversed());
        double value=score(x);
        return new Prediction(value,value>=threshold?"REVIEW":"ALLOW",factors);
    }

    private static double ratio(double n,double d){return d==0?0:n/d;}
    private Metrics metrics(List<Point> points,double threshold,boolean rules){
        int tp=0,fp=0,tn=0,fn=0;
        for(var point:points){
            boolean flagged=rules?point.rule:point.score>=threshold;
            if(flagged){if(point.fraud)tp++;else fp++;}
            else {if(point.fraud)fn++;else tn++;}
        }
        return new Metrics(tp,fp,tn,fn,ratio(tp,tp+fp),ratio(tp,tp+fn),ratio(2*tp,2*tp+fp+fn),ratio(fp,tn+fp));
    }

    Report report(double threshold){
        return new Report(VERSION,TRAIN,VALIDATION,TEST,auc,threshold,review,metrics(test,threshold,false),metrics(test,threshold,true));
    }
}
