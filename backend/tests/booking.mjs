import assert from 'node:assert/strict';
import {randomUUID,randomInt} from 'node:crypto';
const base=process.argv[2]+'/api/v1';
function client(){
  const cookies={};
  return async (path,body,method=body?'POST':'GET',expected=200,key=randomUUID())=>{
    const headers={'Content-Type':'application/json','Idempotency-Key':key,
      Cookie:Object.entries(cookies).map(([k,v])=>k+'='+v).join('; ')};
    if(cookies['XSRF-TOKEN']) headers['X-XSRF-TOKEN']=cookies['XSRF-TOKEN'];
    const res=await fetch(base+path,{method,headers,body:JSON.stringify(body)});
    for(const item of res.headers.getSetCookie()){
      const [k,v]=item.split(';')[0].split('=');
      cookies[k]=v;
    }
    const raw=await res.text();
    assert.ok([expected].flat().includes(res.status),method+' '+path+' '+res.status+' '+raw.slice(0,300));
    return raw?JSON.parse(raw):null;
  };
}
const a=client(),b=client();
const staff=client();
await staff('/auth/session');
await staff('/auth/operator',{code:'invalid'},'POST',401);
const operator=await staff('/auth/operator',{code:process.env.LOCO_OPERATOR_CODE});
assert.equal(operator.operator,true);
await staff('/passengers',undefined,'GET',403);
const lab=await staff('/lab/evaluate',{features:{attempts:12,declines:5,cancellations:4,logins:5,passengers:4}});
assert.equal(lab.report.threshold,lab.report.activeThreshold);
assert.equal(lab.prediction.action,'REVIEW');
assert.equal(lab.report.testing,1200);
console.log('Synthetic evaluation',lab.report);
await staff('/lab/evaluate',{features:{attempts:-1,declines:0,cancellations:0,logins:1,passengers:1},threshold:0},'POST',400);
const phone=()=>({phone:'9'+randomInt(100000000,999999999)});
async function login(c){
  assert.equal((await c('/auth/session')).signedIn,false);
  const mobile=phone(), password=randomUUID();
  const {challenge,demoCode}=await c('/auth/otp',mobile);
  const data={mobile,challenge,password,code:demoCode};
  await c('/auth/verify',{...data,code:demoCode==='111111'?'222222':'111111'},'POST',401);
  await c('/auth/verify',data);
  await c('/auth/verify',data,'POST',401);
  assert.equal((await c('/auth/session')).signedIn,true);
  return {mobile,password};
}
await a('/passengers',undefined,'GET',401);
const creds=await login(a);
await login(b);
const passengers=async c=>Promise.all(Array.from({length:6},(_,i)=>c('/passengers',
  {name:'Demo '+i,age:30,preference:i?'ANY':'WINDOW',assistance:''})));
const pa=await passengers(a),pb=await passengers(b);
await b('/passengers/'+pa[0].id,pa[0].profile,'PUT',404);
await a('/passengers/'+pa[0].id,{...pa[0].profile,name:'Saved rider'},'PUT');
assert.ok((await a('/passengers')).some(p=>p.profile.name==='Saved rider'));
const date=new Date(Date.now()+19800000+86400000*Number(process.env.LOCO_TEST_DAY||2)).toISOString().slice(0,10);
const dashboard='/admin?date='+date;
await a(dashboard,undefined,'GET',403);
const before=await staff(dashboard);
const service=before.trains.find(t=>t.service==='R01');
const sales='/admin/runs/'+service.id;
const close={status:'CLOSED',reason:'Test service controls'};
await a(sales,close,'POST',403);
await staff(sales,{...close,reason:''},'POST',400);
await staff(sales,close);
try{
  await staff(sales,close,'POST',409);
  assert.equal((await a('/trips?from=DDR&to=PUNE&date='+date)).length,0);
} finally {await staff(sales,{...close,status:'OPEN'});}
assert.equal((await staff(dashboard)).changes[0].action,'OPEN');
const advice=await a('/assist',{question:'Cheapest Borivali to Pune '+date});
assert.equal(advice.from,'BVI');
assert.equal(advice.to,'PUNE');
assert.match(advice.text,/₹190/);
assert.equal((await a('/assist',{question:'Delete all bookings'})).tool,'Help');
assert.equal((await a('/assist',{question:'List stations'})).tool,'Station directory');
const search=async (from,to)=> (await a('/trips?from='+from+'&to='+to+'&date='+date))
  .find(t=>t.legs.at(-1).travelClass==='CC' && (from==='BVI'?t.legs.length===2:t.legs.length===1));
const request=(trip,list)=>({date,from:trip.legs[0].origin,to:trip.legs.at(-1).destination,
  legs:trip.legs,passengers:list.map(p=>p.id),total:trip.paise*list.length});
const hold=(c,trip,list,expected=200,key)=>c('/bookings',request(trip,list),'POST',expected,key);
const path=o=>'/bookings/'+o.order.id;
const directory=await a('/stations');
assert.ok(directory.length>=135);
assert.ok(directory.every(s=>Number.isFinite(s.lat)&&Number.isFinite(s.lon)));
for(const [origin,destination] of [['NDLS','JP'],['JP','NDLS'],['SBC','MAS'],['HWH','PURI'],['CSMT','MAO']]){
  const regional=await search(origin,destination);
  assert.ok(regional.legs[0].available>0);
}
const trial=await hold(b,await search('JP','NDLS'),pb.slice(0,1));
assert.equal(trial.order.state,'HELD');
await b(path(trial)+'/cancel',[]);
assert.equal((await search('JP','NDLS')).legs[0].available,24);
const mixed=await search('BVI','PUNE');
const key=randomUUID();
await hold(b,mixed,pa,404);
await a('/bookings',{...request(mixed,pa),total:1},'POST',409);
const order=await hold(a,mixed,pa.slice(0,2),200,key);
assert.equal((await hold(a,mixed,pa.slice(0,2),200,key)).order.id,order.order.id);
await hold(a,mixed,pa,409,key);
await b(path(order),undefined,'GET',404);
const pay=path(order)+'/pay?success=true';
const [paid,replay]=await Promise.all([a(pay,{}),a(pay,{})]);
assert.ok(paid.legs[1].pnr && paid.legs[0].ticket && paid.legs[1].ticket);
assert.equal(paid.legs[1].ticket,replay.legs[1].ticket);
const lookup={question:'PNR '+paid.legs[1].pnr};
assert.equal((await a('/assist',lookup)).booking,paid.order.id);
assert.equal((await b('/assist',lookup)).booking,null);
assert.equal((await a('/assist',{question:'my latest booking'})).booking,paid.order.id);
const after=await staff(dashboard);
// Regional hold and mixed booking each count once, including after retries.
assert.equal(after.signals.scored,before.signals.scored+2);
assert.equal(after.summary.gross,before.summary.gross+paid.order.total);
assert.equal(paid.legs[0].riders[0].seat,null);
assert.ok(paid.legs[1].riders[0].seat);
const check=(scenario,retry=false)=>a('/eligibility',{station:'BVI',scenario,retry});
assert.equal((await check('INSIDE')).trace.action,'ALLOW');
assert.equal((await check('EDGE')).trace.action,'RECHECK');
assert.equal((await check('OUTSIDE',true)).trace.action,'STEP_UP');
assert.equal((await check('POOR')).trace.coverage,0);
const fix={lat:19.23,lon:72.857,accuracy:10,time:new Date().toISOString()};
await a('/eligibility',{station:'BVI',fix},'POST',422);
assert.equal((await a('/eligibility',{station:'BVI',fix,consent:true})).nearest,'BVI');
const reserved=paid.legs[1], prefix='/tickets/'+reserved.ticket;
const present=()=>a(prefix+'/presentation',{});
const first=await present(), second=await present();
assert.ok(second.preview && second.image.startsWith('data:image/png;base64,'));
assert.notEqual(first.token,second.token);
await b(prefix+'/presentation',{},'POST',404);
const inspect=(client,token,status=200,test=true)=>client('/inspections?rehearsal='+test,
  {ticketId:reserved.ticket,runId:reserved.ride.runId,travelClass:reserved.ride.travelClass,token},'POST',status);
await inspect(a,first.token,409);
await inspect(a,second.token+'X',422);
await inspect(b,second.token,403);
await inspect(a,second.token,403,false);
const scans=await Promise.all([inspect(a,second.token,[200,409]),inspect(a,second.token,[200,409])]);
assert.equal(scans.filter(s=>s.result==='DEMO_ONLY').length,1);
const journey=prefix+'/journey';
await a(journey,{simulation:false,consent:true},'POST',409);
await b(journey,{simulation:true},'POST',404);
const rehearsal=await a(journey,{simulation:true});
const step=deviation=>a(journey+'/observations',{id:rehearsal.session.id,deviation});
assert.equal((await step(false)).session.lastStop,1);
assert.equal((await step(true)).session.state,'UNCERTAIN');
for(let i=1;i<rehearsal.stops.length;i++){
  const view=await step(false);
  assert.equal(view.session.lastStop,i+1);
  if(i===rehearsal.stops.length-1) assert.equal(view.session.state,'ARRIVED');
}
assert.equal((await a(journey)).session,null);
const open=await a(journey,{simulation:true});
await a(journey+'/'+open.session.id,undefined,'DELETE');
const beforeRefund=await present();
const cancel=path(order)+'/cancel';
const one=[paid.legs[1].riders[0].id];
const partial=await a(cancel,one);
await inspect(a,beforeRefund.token,409);
assert.equal((await inspect(a,(await present()).token)).passengers,1);
assert.equal(partial.order.refunded,mixed.legs[1].paise);
assert.equal((await a(cancel,one)).order.refunded,partial.order.refunded);
const rest=partial.legs.flatMap(l=>l.riders.filter(r=>r.state==='CONFIRMED').map(r=>r.id));
assert.equal((await a(cancel,rest)).order.refunded,paid.order.total);
await a(prefix+'/presentation',{},'POST',410);
await a(journey,{simulation:true},'POST',410);
console.log('PASS geofencing, TRACE, QR rotation and consumption, journey replay and cancellation');
const trip=await search('DDR','PUNE');
assert.equal(trip.legs[0].available,24);
const holds=[];
for(const n of [6,6,6,5]) holds.push(await hold(a,trip,pa.slice(0,n)));
assert.equal((await search('DDR','PUNE')).legs[0].available,1);
const race=await Promise.all([hold(a,trip,[pa[0]],[200,409]),hold(b,trip,[pb[0]],[200,409])]);
assert.equal(race.filter(x=>x.order).length,1);
const winner=race.findIndex(x=>x.order);
assert.equal((await [a,b][winner](path(race[winner])+'/pay?success=false',{})).order.state,'FAILED');
for(const h of holds) await a(path(h)+'/cancel',[]);
assert.equal((await search('DDR','PUNE')).legs[0].available,24);
await a('/passengers/'+pa[0].id,undefined,'DELETE');
assert.equal((await a(path(order))).legs[0].riders[0].name,'Saved rider');
await a('/auth/logout',{});
await a('/bookings',undefined,'GET',401);
const {challenge,demoCode}=await a('/auth/otp',creds.mobile);
await a('/auth/verify',{...creds,challenge,code:demoCode,password:'wrong-password'},'POST',401);
await a('/auth/verify',{...creds,challenge,code:demoCode});
assert.ok((await a('/bookings')).some(o=>o.order.id===order.order.id));
for(let i=0;i<6;i++){
  const h=await hold(a,trip,[pa[1]]);
  await a(path(h)+'/pay?success=false',{});
}
const board=await staff(dashboard);
assert.ok(board.signals.flagged>before.signals.flagged);
assert.equal(board.summary.refunded,before.summary.refunded+paid.order.total);
const review='/admin/reviews/'+board.cases[0].id;
const resolution={outcome:'DISMISSED',reason:'Synthetic activity'};
await b(review,resolution,'POST',403);
await staff(review,resolution);
await staff(review,resolution,'POST',409);
assert.equal((await staff(dashboard)).signals.pending,board.signals.pending-1);
await staff('/auth/logout',{});
await staff(dashboard,undefined,'GET',401);
console.log('PASS ML, security lab, assistant ownership, operator access, service controls, audit and review');
console.log('PASS OTP, passwords, ownership, profiles, mixed itinerary, payment replay, refunds, last-seat race and history');
