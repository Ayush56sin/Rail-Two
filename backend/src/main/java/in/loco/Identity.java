package in.loco;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.encrypt.*;
import org.springframework.security.crypto.password.Pbkdf2PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@Profile("demo")
@RequestMapping("/api/v1")
class Identity {
    private final JdbcClient db;
    private final ObjectMapper json;
    private final BytesEncryptor cipher;
    private final String key;
    @Value("${LOCO_OPERATOR_CODE:}")
    private String operatorCode;
    private final SecureRandom random = new SecureRandom();
    private final Pbkdf2PasswordEncoder passwords = Pbkdf2PasswordEncoder.defaultsForSpringSecurity_v5_8();

    Identity(JdbcClient db, ObjectMapper json, @Value("${LOCO_DATA_KEY}") String key) {
        if (key.length()<32) throw new IllegalArgumentException("LOCO_DATA_KEY requires 32+ random characters");
        this.db=db;
        this.json=json;
        this.key=key;
        this.cipher=Encryptors.stronger(key,"4c4f434f2d76332d64656d6f");
    }

    static String digest(String input) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    Optional<Long> owner(String secret) {
        return db.sql("""
            SELECT a.id FROM login_session s JOIN device d ON s.device_id=d.id
            JOIN account a ON a.id=d.owner_id WHERE s.refresh_digest=? AND s.revoked_at IS NULL
            AND s.expires_at>now() AND d.revoked_at IS NULL AND NOT a.disabled
            """).param(digest(secret)).query(Long.class).optional();
    }

    static long uid(Principal p) { return Long.parseLong(p.getName()); }
    static ResponseStatusException error(int status,String message) {
        return new ResponseStatusException(HttpStatus.valueOf(status),message);
    }

    record Phone(@NotNull @Pattern(regexp="[6-9][0-9]{9}") String phone) {}
    record Login(@NotNull UUID challenge, @NotNull @Pattern(regexp="[0-9]{6}") String code,
                 @Valid @NotNull Phone mobile, @NotNull @Size(min=8,max=100) String password) {}

    @PostMapping("/auth/otp")
    @Transactional
    Map<String,Object> otp(@Valid @RequestBody Phone mobile) {
        String phone=digest(key+":phone:"+mobile.phone);
        db.sql("SELECT pg_advisory_xact_lock(hashtext(?))").param(phone).query((rs,n)->true).single();
        int recent=db.sql("SELECT count(*) FROM otp_challenge WHERE phone_digest=? AND expires_at>now()")
                .param(phone).query(Integer.class).single();
        if (recent>=5) throw error(429,"Five codes requested. Try again in five minutes.");
        db.sql("UPDATE otp_challenge SET used_at=now() WHERE phone_digest=? AND used_at IS NULL").param(phone).update();
        String code="%06d".formatted(random.nextInt(1000000));
        UUID id=UUID.randomUUID();
        db.sql("INSERT INTO otp_challenge(id,phone_digest,secret_digest,expires_at) VALUES(?,?,?,now()+interval '5 minutes')")
            .params(id,phone,digest(key+id+code)).update();
        return Map.of("challenge",id,"demoCode",code);
    }

    @PostMapping("/auth/verify")
    @Transactional(noRollbackFor=ResponseStatusException.class)
    Map<String,Boolean> verify(@Valid @RequestBody Login login,HttpServletResponse response) {
        String phone=digest(key+":phone:"+login.mobile.phone);
        var denied=error(401,"Invalid or expired code, phone or password.");
        String expected=db.sql("""
            UPDATE otp_challenge SET attempts=attempts+1 WHERE id=? AND phone_digest=?
            AND expires_at>now() AND used_at IS NULL AND attempts<5 RETURNING secret_digest
            """).params(login.challenge,phone).query(String.class).optional().orElseThrow(()->denied);
        if (!MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                digest(key+login.challenge+login.code).getBytes(StandardCharsets.UTF_8))) throw denied;
        var account=db.sql("SELECT id,password_hash,disabled FROM account WHERE phone_digest=?")
                .param(phone).query().listOfRows().stream().findFirst();
        long user;
        if(account.isPresent()) {
            var row=account.get();
            if(Boolean.TRUE.equals(row.get("disabled")) ||
                !passwords.matches(login.password,(String)row.get("password_hash"))) throw denied;
            user=(Long)row.get("id");
        } else {
            user=db.sql("INSERT INTO account(phone_digest,phone_cipher,password_hash) VALUES(?,?,?) RETURNING id")
                .params(phone,cipher.encrypt(login.mobile.phone.getBytes(StandardCharsets.UTF_8)),passwords.encode(login.password))
                .query(Long.class).single();
            db.sql("INSERT INTO account_role VALUES(?,'PASSENGER')").param(user).update();
        }
        db.sql("UPDATE otp_challenge SET used_at=now() WHERE id=?").param(login.challenge).update();
        return beginSession(user,response);
    }

    List<String> roles(long owner) {
        return db.sql("SELECT role FROM account_role WHERE owner_id=?").param(owner).query(String.class).list();
    }

    record StaffLogin(@NotBlank @Size(max=100) String code) {}

    @PostMapping("/auth/operator")
    @Transactional
    Map<String,Boolean> staff(@Valid @RequestBody StaffLogin login,HttpServletResponse response) {
        if(operatorCode.length()<32 || !MessageDigest.isEqual(operatorCode.getBytes(StandardCharsets.UTF_8),
                login.code.strip().getBytes(StandardCharsets.UTF_8))) throw error(401,"Invalid local operator code.");
        long user=db.sql("""
            INSERT INTO account(phone_digest,phone_cipher) VALUES('local-demo-operator',?)
            ON CONFLICT(phone_digest) DO UPDATE SET phone_digest=excluded.phone_digest
            WHERE NOT account.disabled RETURNING id
            """).param(cipher.encrypt("operator".getBytes(StandardCharsets.UTF_8))).query(Long.class)
            .optional().orElseThrow(()->error(403,"Operator disabled."));
        db.sql("INSERT INTO account_role VALUES(?,'OPERATOR') ON CONFLICT DO NOTHING").param(user).update();
        return beginSession(user,response);
    }

    private Map<String,Boolean> beginSession(long user,HttpServletResponse response) {
        UUID device=db.sql("INSERT INTO device(owner_id,platform) VALUES(?,'WEB') RETURNING id")
                .param(user).query(UUID.class).single();
        byte[] bytes=new byte[32];
        random.nextBytes(bytes);
        String token=HexFormat.of().formatHex(bytes);
        db.sql("INSERT INTO login_session(device_id,refresh_digest,expires_at) VALUES(?,?,now()+interval '8 hours')")
                .params(device,digest(token)).update();
        cookie(response,token,28800);
        return Map.of("signedIn",true,"operator",roles(user).contains("OPERATOR"));
    }

    private void cookie(HttpServletResponse response,String value,int seconds) {
        response.addHeader("Set-Cookie",ResponseCookie.from("LOCO",value).httpOnly(true)
            .path("/api").sameSite("Strict").maxAge(seconds).build().toString());
    }

    @GetMapping("/auth/session")
    Map<String,Boolean> session(Principal p) {
        return Map.of("signedIn",p!=null,"operator",p!=null&&roles(uid(p)).contains("OPERATOR"));
    }

    @PostMapping("/auth/logout")
    void logout(@CookieValue(name="LOCO",defaultValue="") String token,HttpServletResponse response) {
        db.sql("UPDATE login_session SET revoked_at=now() WHERE refresh_digest=?").param(digest(token)).update();
        cookie(response,"",0);
    }

    record ProfileData(@NotBlank @Size(max=70) String name, @Min(1) @Max(120) int age,
                       @NotNull @Pattern(regexp="ANY|WINDOW|AISLE") String preference,
                       @Size(max=160) String assistance) {}
    record Rider(UUID id, ProfileData profile) {}

    private byte[] encrypt(ProfileData data) {
        try { return cipher.encrypt(json.writeValueAsBytes(data)); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }
    ProfileData decode(byte[] data) {
        try { return json.readValue(cipher.decrypt(data),ProfileData.class); }
        catch (Exception e) { throw new IllegalStateException("Passenger data key mismatch",e); }
    }

    @GetMapping("/passengers")
    List<Rider> passengers(Principal p) {
        return db.sql("SELECT id,profile_cipher FROM passenger WHERE owner_id=? ORDER BY id").param(uid(p))
            .query((rs,n)->new Rider(rs.getObject(1,UUID.class),decode(rs.getBytes(2)))).list();
    }

    @PostMapping("/passengers")
    Rider create(Principal p,@Valid @RequestBody ProfileData data) {
        return new Rider(db.sql("INSERT INTO passenger(owner_id,profile_cipher) VALUES(?,?) RETURNING id")
                .params(uid(p),encrypt(data)).query(UUID.class).single(),data);
    }

    @PutMapping("/passengers/{id}")
    Rider edit(Principal p,@PathVariable UUID id,@Valid @RequestBody ProfileData data) {
        if(db.sql("UPDATE passenger SET profile_cipher=? WHERE id=? AND owner_id=?")
                .params(encrypt(data),id,uid(p)).update()!=1) throw error(404,"Passenger unavailable.");
        return new Rider(id,data);
    }

    @DeleteMapping("/passengers/{id}")
    void remove(Principal p,@PathVariable UUID id) {
        if(db.sql("DELETE FROM passenger WHERE id=? AND owner_id=?").params(id,uid(p)).update()!=1)
            throw error(404,"Passenger unavailable.");
    }
}
