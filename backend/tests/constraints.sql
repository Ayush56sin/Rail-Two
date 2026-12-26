-- Run inside a transaction after loading the demo fixtures.
DO $$
DECLARE
  u bigint; q uuid; b uuid; l uuid; e uuid; r bigint; i int;
BEGIN
  SELECT min(id) INTO STRICT r FROM run WHERE service='R01';
  INSERT INTO account(phone_digest,phone_cipher) VALUES (gen_random_uuid()::text,'demo') RETURNING id INTO u;
  INSERT INTO quote(owner_id,snapshot,paise,expires_at) VALUES(u,'{}',100,now()+interval '5 min') RETURNING id INTO q;
  INSERT INTO booking(owner_id,quote_id,request_key,request_hash,state,hold_until)
    VALUES(u,q,'k','h','HELD',now()+interval '5 min') RETURNING id INTO b;
  FOR i IN 1..3 LOOP
    INSERT INTO leg(booking_id,position,product,run_id,board,alight,class_code,terms,paise)
      VALUES(b,i,'RESERVED',r,CASE WHEN i=2 THEN 2 ELSE 1 END,CASE WHEN i=1 THEN 2 ELSE 3 END,'CC','{}',100)
      RETURNING id INTO l;
    INSERT INTO entitlement(leg_id,rider_no,rider_cipher,state) VALUES(l,1,'demo','PENDING') RETURNING id INTO e;
    BEGIN
      INSERT INTO allocation(entitlement_id,leg_id,run_id,coach,label,board,alight,state,strategy)
        SELECT e,l,r,'CC1','1',board,alight,'HELD','fixture' FROM leg WHERE id=l;
      IF i=3 THEN RAISE EXCEPTION 'overlap admitted'; END IF;
    EXCEPTION WHEN exclusion_violation THEN
      IF i<>3 THEN RAISE; END IF;
    END;
  END LOOP;
  UPDATE allocation SET state='RELEASED' WHERE leg_id IN (SELECT id FROM leg WHERE booking_id=b);
  INSERT INTO allocation(entitlement_id,leg_id,run_id,coach,label,board,alight,state,strategy)
    VALUES(e,l,r,'CC1','1',1,3,'CONFIRMED','fixture');
  BEGIN
    INSERT INTO allocation(entitlement_id,leg_id,run_id,coach,label,slot,board,alight,state,strategy)
      VALUES(e,l,r,'CC1','2',2,1,3,'HELD','fixture');
    RAISE EXCEPTION 'invalid slot admitted';
  EXCEPTION WHEN check_violation THEN NULL;
  END;
  RAISE NOTICE 'Adjacent reuse, conflict, release and capacity passed';
END $$;
