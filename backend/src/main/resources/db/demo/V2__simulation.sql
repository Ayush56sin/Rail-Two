INSERT INTO station VALUES
('BVI','Borivali',19.23,72.857,8),('ADH','Andheri',19.119,72.846,8),
('DDR','Dadar',19.018,72.843,18),('CCG','Churchgate',18.935,72.827,8),
('TNA','Thane',19.186,72.976,12),('PUNE','Pune Junction',18.528,73.874,12),
('ST','Surat',21.204,72.84,10),('ADI','Ahmedabad',23.025,72.601,12),
('NK','Nashik Road',19.948,73.842,10),('PNVL','Panvel',18.99,73.121,8),
('VSH','Vashi',19.064,72.998,8),('CSMT','Mumbai CSMT',18.94,72.835,15);
INSERT INTO policy(kind,version,rules,valid_from) VALUES ('FARE','demo-1','{"simulation":true}',now());
INSERT INTO service VALUES
('L01','Western Fast','Western','UNRESERVED'),('L02','Western Local','Western','UNRESERVED'),
('L03','Central Local','Central','UNRESERVED'),('L04','Harbour Local','Harbour','UNRESERVED'),
('L05','Trans-Harbour Local','Trans-Harbour','UNRESERVED'),
('R01','Deccan Express Demo','Intercity','RESERVED'),('R02','Gujarat Express Demo','Intercity','RESERVED'),
('R03','Nashik Express Demo','Intercity','RESERVED');
INSERT INTO run(service,service_day)
SELECT code,(now() AT TIME ZONE 'Asia/Kolkata')::date + n FROM service CROSS JOIN generate_series(0,60) n;
WITH pattern(service,stations,minutes) AS (VALUES
 ('L01',ARRAY['BVI','ADH','DDR','CCG'],ARRAY[390,404,423,440]),
 ('L02',ARRAY['CCG','DDR','ADH','BVI'],ARRAY[1030,1050,1070,1090]),
 ('L03',ARRAY['CSMT','DDR','TNA'],ARRAY[420,436,470]),
 ('L04',ARRAY['CSMT','VSH','PNVL'],ARRAY[540,581,616]),
 ('L05',ARRAY['TNA','VSH','PNVL'],ARRAY[630,658,687]),
 ('R01',ARRAY['CSMT','DDR','TNA','PUNE'],ARRAY[440,460,490,650]),
 ('R02',ARRAY['DDR','BVI','ST','ADI'],ARRAY[535,561,734,895]),
 ('R03',ARRAY['CSMT','DDR','TNA','NK'],ARRAY[710,727,750,920])
), times AS (
 SELECT r.id,i,stations[i] AS station,
 (r.service_day + minutes[i]*interval '1 minute') AT TIME ZONE 'Asia/Kolkata' AS t
 FROM pattern p JOIN run r USING(service) CROSS JOIN LATERAL generate_subscripts(stations,1) i
)
INSERT INTO stop SELECT id,i,station,t,t+interval '1 minute' FROM times;
INSERT INTO fare
SELECT a.run_id,a.seq,b.seq,c.code,p.id,(b.seq-a.seq)*c.rate
FROM stop a JOIN stop b ON a.run_id=b.run_id AND a.seq<b.seq
JOIN run r ON r.id=a.run_id JOIN service s ON s.code=r.service
JOIN (VALUES ('RESERVED','CC',18500),('RESERVED','2S',8500),
 ('UNRESERVED','II',1000),('UNRESERVED','I',4500)) c(product,code,rate) ON s.product=c.product
JOIN policy p ON p.kind='FARE' AND p.version='demo-1';
INSERT INTO seat(run_id,coach,label,class_code,quota,berth)
SELECT r.id,c.code||'1',n::text,c.code,'GENERAL','CHAIR'
FROM run r JOIN service s ON r.service=s.code CROSS JOIN (VALUES ('CC'),('2S')) c(code)
CROSS JOIN generate_series(1,24) n WHERE s.product='RESERVED';
