package in.loco;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FraudModelTest {
    private final FraudModel model=new FraudModel();

    @Test void highActivityAndRepeatedDeclinesIncreaseReviewScore(){
        var regular=model.predict(new FraudModel.Features(1,0,0,1,1),.65);
        var burst=model.predict(new FraudModel.Features(12,6,4,8,4),.65);
        assertEquals("ALLOW",regular.action());
        assertEquals("REVIEW",burst.action());
        assertTrue(regular.score()<burst.score());
    }

    @Test void testSplitIsRepeatableAndThresholdIsLocal(){
        var r=model.report(.65);
        var m=r.model();
        assertEquals(r.testing(),m.tp()+m.tn()+m.fp()+m.fn());
        assertEquals(1200,r.testing());
        assertTrue(r.auc()>.5 && r.auc()<1);
        assertTrue(model.report(.9).model().fp()<=model.report(.1).model().fp());
        assertEquals(r,new FraudModel().report(.65));
        assertEquals(r.baseline(),model.report(.9).baseline());
    }
}
