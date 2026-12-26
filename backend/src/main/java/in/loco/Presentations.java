package in.loco;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.qrcode.QRCodeWriter;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.Instant;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import javax.imageio.ImageIO;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import static in.loco.Identity.*;

@RestController
@Profile("demo")
@RequestMapping("/api/v1")
@Transactional
class Presentations {
    private final JdbcClient db;
    private final TicketAccess tickets;
    private final SecretKeySpec signingKey;
    Presentations(JdbcClient db,TicketAccess tickets,@Value("${LOCO_DATA_KEY}") String key){
        this.db=db; this.tickets=tickets;
        this.signingKey=new SecretKeySpec(HexFormat.of().parseHex(digest("loco-presentation-v1:"+key)),"HmacSHA256");
    }

    record Display(String token,String image,Instant serverTime,Instant expiresAt,boolean preview) {}
    record Scan(@NotBlank @Size(max=300) String token,@NotNull UUID ticketId, long runId,@NotBlank String travelClass) {}
    record Verdict(String result,int passengers,String travelClass) {}
    record Assignment(long runId,String name,java.time.LocalDate day,String travelClass) {}

    @GetMapping("/duties")
    public List<Assignment> duties(Principal principal) {
        return db.sql("""
            SELECT DISTINCT d.run_id,s.name,r.service_day AS day,f.class_code AS travel_class
            FROM duty d JOIN account_role a ON a.owner_id=d.examiner
            JOIN run r ON r.id=d.run_id JOIN service s ON s.code=r.service JOIN fare f ON f.run_id=r.id
            WHERE d.examiner=? AND a.role='EXAMINER' AND r.status<>'CANCELLED'
            ORDER BY day,s.name,travel_class
            """).param(uid(principal)).query(Assignment.class).list();
    }

    private String signature(String body) {
        try {
            var mac=Mac.getInstance("HmacSHA256");
            mac.init(signingKey);
            return Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal(body.getBytes(StandardCharsets.US_ASCII)));
        } catch(GeneralSecurityException ex){ throw new IllegalStateException(ex); }
    }

    static String png(String text) {
        try {
            var pixels=new QRCodeWriter().encode(text,BarcodeFormat.QR_CODE,320,320);
            var image=new BufferedImage(320,320,BufferedImage.TYPE_BYTE_BINARY);
            for(int y=0;y<320;y++) for(int x=0;x<320;x++)
                image.setRGB(x,y,pixels.get(x,y)?0:0xffffff);
            var out=new ByteArrayOutputStream();
            ImageIO.write(image,"png",out);
            return "data:image/png;base64,"+Base64.getEncoder().encodeToString(out.toByteArray());
        } catch(Exception ex){ throw new IllegalStateException("Could not render ticket",ex); }
    }

    @PostMapping("/tickets/{ticket}/presentation")
    public Display issue(Principal principal,@PathVariable UUID ticket) {
        var pass=tickets.owned(ticket,uid(principal));
        Instant now=tickets.now();
        pass.valid(now);
        boolean preview=!pass.live(now);
        Instant boundary=preview?pass.validFrom():pass.validUntil();
        Instant until=now.plusSeconds(30).isBefore(boundary)?now.plusSeconds(30):boundary;
        String audience=preview?"PREVIEW":"INSPECT";
        String nonce=UUID.randomUUID().toString();
        String body="LC1."+ticket+"."+nonce+"."+until.toEpochMilli()+"."+audience;
        String token=body+"."+signature(body);
        db.sql("""
            UPDATE presentation SET revoked_at=clock_timestamp() WHERE ticket_id=? AND consumed_at IS NULL
            AND revoked_at IS NULL AND expires_at>clock_timestamp()
            """).param(ticket).update();
        db.sql("INSERT INTO presentation(nonce_digest,ticket_id,key_id,expires_at,audience) VALUES(?,?,'v1',?,?)")
            .params(digest(nonce),ticket,java.sql.Timestamp.from(until),audience).update();
        return new Display(token,png(token),now,until,preview);
    }

    @PostMapping("/inspections")
    public Verdict inspect(Principal principal,@Valid @RequestBody Scan scan,@RequestParam(defaultValue="false") boolean rehearsal) {
        long actor=uid(principal);
        String[] parts=scan.token.split("\\.",-1);
        if(parts.length!=6 || !parts[0].equals("LC1") || !parts[1].equals(scan.ticketId.toString())
            || !scan.token.matches("[a-zA-Z0-9._-]+") ||
            !MessageDigest.isEqual(signature(scan.token.substring(0,scan.token.lastIndexOf('.'))).getBytes(StandardCharsets.US_ASCII),
                parts[5].getBytes(StandardCharsets.US_ASCII))) throw error(422,"Invalid QR signature or ticket.");
        var pass=tickets.lock(scan.ticketId);
        if(rehearsal) {
            if(actor!=pass.ownerId()) throw error(403,"Only the ticket owner can test this code.");
        } else if(!db.sql("""
            SELECT EXISTS(SELECT FROM duty d JOIN account_role a ON a.owner_id=d.examiner
              WHERE d.run_id=? AND d.examiner=? AND a.role='EXAMINER')
            """).params(pass.runId(),actor).query(Boolean.class).single()) {
            throw error(403,"Examiner assignment required.");
        }
        Instant now=tickets.now();
        pass.valid(now);
        if(pass.runId()!=scan.runId || !pass.travelClass().equals(scan.travelClass))
            throw error(422,"Wrong service or class.");
        if(!rehearsal && (!pass.live(now) || !parts[4].equals("INSPECT")))
            throw error(409,"Outside the permitted travel window.");
        String hash=digest(parts[2]);
        int rows=db.sql("""
            UPDATE presentation SET consumed_at=clock_timestamp() WHERE nonce_digest=? AND ticket_id=?
              AND audience=? AND key_id='v1' AND consumed_at IS NULL AND revoked_at IS NULL AND expires_at>clock_timestamp()
            """).params(hash,pass.id(),parts[4]).update();
        if(rows!=1) throw error(409,"Code expired, replaced or already scanned. Request a fresh QR.");
        if(!rehearsal) db.sql("""
            INSERT INTO inspection(nonce_digest,examiner,run_id,purpose,outcome) VALUES(?,?,?,'ON_BOARD','ACCEPTED')
            """).params(hash,actor,pass.runId()).update();
        return new Verdict(rehearsal?"DEMO_ONLY":"ACCEPTED",pass.riders(),pass.travelClass());
    }
}
