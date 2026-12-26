package in.loco;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.*;
import com.google.zxing.*;
import com.google.zxing.qrcode.QRCodeReader;
import com.google.zxing.common.HybridBinarizer;
import java.io.ByteArrayInputStream;
import javax.imageio.ImageIO;

class TraceTest {
    final Instant now=Instant.parse("2026-12-22T07:00:00Z");
    final Trace.Stop a=new Trace.Stop("A","A",19,72,250,now,1);
    final Trace.Stop b=new Trace.Stop("B","B",19.1,72,250,now.plusSeconds(800),2);

    @Test void discBoundaries(){
        assertEquals(0,Trace.overlap(500,250,250));
        assertEquals(1,Trace.overlap(200,50,250));
        assertEquals(.25,Trace.overlap(0,500,250));
        assertEquals(.5,Trace.overlap(250,10,250),.01);
        assertTrue(Trace.cells(a.point(),250).size()>1);
    }

    @Test void movementAndUncertainty(){
        var route=List.of(a,b);
        assertEquals("REVIEW",Trace.evaluate(b,b.sample(now),a.sample(now.minusSeconds(3)),route,true,false,0,now).action());
        assertEquals("ALLOW",Trace.evaluate(b,b.sample(now),a.sample(now.minusSeconds(800)),route,true,false,0,now).action());
        assertThrows(org.springframework.web.server.ResponseStatusException.class,()->a.sample(now.minusSeconds(100)).validate(now));
        assertThrows(org.springframework.web.server.ResponseStatusException.class,()->Trace.evaluate(a,a.sample(now),a.sample(now),route,true,false,0,now));
    }

    @Test void qrRoundTrip() throws Exception {
        String token="LC1."+UUID.randomUUID()+"."+UUID.randomUUID()+".1234567890000.PREVIEW."+"a".repeat(43);
        var png=Presentations.png(token).split(",")[1];
        var image=ImageIO.read(new ByteArrayInputStream(Base64.getDecoder().decode(png)));
        int w=image.getWidth(),h=image.getHeight();
        var source=new RGBLuminanceSource(w,h,image.getRGB(0,0,w,h,null,0,w));
        assertEquals(token,new QRCodeReader().decode(new BinaryBitmap(new HybridBinarizer(source))).getText());
    }
}
