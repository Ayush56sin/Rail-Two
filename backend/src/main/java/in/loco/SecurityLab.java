package in.loco;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.*;
import static in.loco.Identity.*;

@RestController
@Profile("demo")
@RequestMapping("/api/v1/lab")
class SecurityLab {
    private final FraudModel model;
    private final JdbcClient db;
    SecurityLab(FraudModel model,JdbcClient db){this.model=model;this.db=db;}

    record Trial(@NotNull @Valid FraudModel.Features features,@Min(1) @Max(99) Integer threshold) {}
    record Result(FraudModel.Report report,FraudModel.Prediction prediction) {}

    @PostMapping("/evaluate")
    Result evaluate(@Valid @RequestBody Trial trial) {
        double threshold=trial.threshold==null?model.threshold():trial.threshold/100.;
        return new Result(model.report(threshold),model.predict(trial.features,threshold));
    }

    // Called only after a new hold was assembled, before commit. No personal fields enter the model.
    void assess(long owner,int passengers) {
        var f=db.sql("""
            SELECT count(*) FILTER (WHERE created_at>now()-interval '15 minutes')::int AS attempts,
              count(*) FILTER (WHERE state='FAILED')::int AS declines,
              count(*) FILTER (WHERE state IN ('CANCELLED','PART_CANCELLED'))::int AS cancellations,
              (SELECT count(*)::int FROM device WHERE owner_id=? AND registered_at>now()-interval '1 day') AS logins,
              ?::int AS passengers FROM booking WHERE owner_id=? AND created_at>now()-interval '1 day'
            """).params(owner,passengers,owner).query(FraudModel.Features.class).single();
        long start=System.nanoTime();
        var prediction=model.predict(f,model.threshold());
        double micros=(System.nanoTime()-start)/1000.;
        String reason=prediction.factors().stream().filter(x->x.contribution()>0)
            .limit(2).map(FraudModel.Factor::name).reduce((a,b)->a+" · "+b).orElse("No elevated signals");
        UUID id=db.sql("""
            INSERT INTO decision(subject_digest,policy_id,model_version,metrics,action,reasons,delete_after)
            SELECT ?,id,?,jsonb_build_object('score',?::float8,'inferenceUs',?::float8,'threshold',?::float8,'mode','BOOKING'),
                ?,ARRAY[?],now()+interval '30 days' FROM policy WHERE kind='BOOKING_RISK' AND version='2'
            RETURNING id
            """).params(digest(UUID.randomUUID().toString()),FraudModel.VERSION,prediction.score(),micros,
                model.threshold(),prediction.action(),reason).query(UUID.class).single();
        if(prediction.action().equals("REVIEW"))
            db.sql("INSERT INTO review_case(decision_id) VALUES(?)").param(id).update();
    }
}
