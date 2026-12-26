import {Component,Input,inject,HostListener} from '@angular/core';
import {HttpClient,HttpErrorResponse} from '@angular/common/http';
import {firstValueFrom} from 'rxjs';
import {FormsModule} from '@angular/forms';
import {PercentPipe} from '@angular/common';

const api='/api/v1/';
interface Trace {
  action:string; reason:string; support:number; coverage:number; station:string;
  metres:number; cell:string; radius:number; overlap:number; sampleSeconds:number;
}
interface Report {trace:Trace; nearest:string; name:string; simulated:boolean}
interface Session {id:string; state:string; mode:string; lastStop:number; alert:string|null}
interface Journey {session:Session|null; stops:string[]; live:boolean; trace:Trace|null}
interface Presentation {image:string; token:string; expiresAt:string; serverTime:string; preview:boolean}

export function locate(){
  return new Promise<{lat:number;lon:number;accuracy:number;time:string}>((resolve,reject)=>{
    if(!navigator.geolocation){reject(new Error('Location is unavailable.'));return;}
    navigator.geolocation.getCurrentPosition(p=>resolve({
      lat:p.coords.latitude,lon:p.coords.longitude,accuracy:p.coords.accuracy,time:new Date(p.timestamp).toISOString()
    }),()=>reject(new Error('Location unavailable. Check permission or use the demo.')),
    {enableHighAccuracy:true,maximumAge:0,timeout:10000});
  });
}

function message(error:unknown){
  return error instanceof HttpErrorResponse ? error.error?.detail||'Connection failed. Reopen the booking to retry.'
    : error instanceof Error ? error.message : 'Please try again.';
}

@Component({
  selector:'trace-card',
  imports:[PercentPipe],
  template:`
    @if(value; as t){
      <div class="evidence" aria-live="polite">
        <div class="summary"><strong>LOCO-TRACE</strong><span class="badge" [class.warn]="t.action!=='ALLOW'">{{t.action}}</span></div>
        <div>{{t.reason}}</div>
        <div class="gauges">
          <label>Support · {{t.support|percent}}<progress max="1" [value]="t.support"></progress></label>
          <label>Evidence · {{t.coverage|percent}}<progress max="1" [value]="t.coverage"></progress></label>
        </div>
        <small>{{t.station}} · {{t.metres}} m from centre · {{t.radius}} m demo radius · {{t.overlap|percent}} overlap</small>
        <small>S2 level 15 · {{t.cell}} · Advisory only</small>
      </div>
    }
  `
})
export class TraceCard {@Input() value?:Trace|null;}

interface Duty {runId:number;name:string;day:string;travelClass:string}

@Component({
  selector:'loco-inspector',
  imports:[FormsModule],
  template:`
    <div class="panel">
      <p>ONLINE INSPECTION</p><h2>Scan a ticket</h2>
      @if(duties.length){
        <label>Assigned train and class
          <select [(ngModel)]="duty" [disabled]="busy" (ngModelChange)="result=''">
            @for(d of duties;track d){<option [ngValue]="d">{{d.day}} · {{d.name}} · {{d.travelClass}}</option>}
          </select>
        </label>
        <small>Scan only during the travel window. An accepted QR is consumed immediately. The photo stays on this device.</small>
        <label>Take or select a QR photo<input type="file" accept="image/*" capture="environment" (change)="scan($event)" [disabled]="busy"></label>
      }@else if(!busy&&!error){
        <div>Only assigned examiners can inspect tickets. To test your own QR, open a confirmed ticket in My bookings and select Test verification.</div>
      }
      @if(busy){<div>Checking…</div>}
      @if(error){<div role="alert">{{error}}</div>}
      @if(result){<div class="notice" aria-live="polite">{{result}}</div>}
    </div>`
})
export class Inspector {
  private http=inject(HttpClient);
  duties:Duty[]=[];
  duty?:Duty;
  busy=true;error='';result='';
  async ngOnInit(){
    try{
      this.duties=await firstValueFrom(this.http.get<Duty[]>(api+'duties'));
      this.duty=this.duties[0];
    }catch(e){this.error=message(e);}finally{this.busy=false;}
  }
  async scan(event:Event){
    const input=event.target as HTMLInputElement;
    const file=input.files?.[0];input.value='';
    if(!file||!this.duty)return;
    this.busy=true;this.error='';this.result='';
    try{
      if(file.size>12_000_000)throw new Error('Choose a smaller photo.');
      const bitmap=await createImageBitmap(file);
      const scale=Math.min(1,1600/Math.max(bitmap.width,bitmap.height));
      const canvas=document.createElement('canvas');
      canvas.width=bitmap.width*scale;canvas.height=bitmap.height*scale;
      const context=canvas.getContext('2d')!;
      context.drawImage(bitmap,0,0,canvas.width,canvas.height);
      bitmap.close();
      const pixels=context.getImageData(0,0,canvas.width,canvas.height);
      const decode=(await import('jsqr')).default;
      const token=decode(pixels.data,pixels.width,pixels.height)?.data;
      if(!token?.startsWith('LC1.'))throw new Error('No LOCO QR found. Try a brighter, closer photo.');
      const verdict=await firstValueFrom(this.http.post<{passengers:number;travelClass:string}>(api+'inspections',{
        token,ticketId:token.split('.')[1],runId:this.duty.runId,travelClass:this.duty.travelClass
      }));
      this.result='Accepted · '+verdict.passengers+' passenger(s) · '+verdict.travelClass;
    }catch(e){this.error=message(e);}finally{this.busy=false;}
  }
}

@Component({
  selector:'station-check',
  imports:[TraceCard,FormsModule],
  template:`
    <div class="panel">
      <p>STATION CHECK · {{station}}</p>
      <h2>Check your boarding zone</h2>
      <small>Optional for this demo. A GPS check sends one reading to LOCO. The raw location is discarded after comparison. You can continue without sharing it.</small>
      <div class="actions">
        <button class="primary" [disabled]="busy" (click)="check(false)">Use my location once</button>
        <select aria-label="Simulated location" [(ngModel)]="scenario" [disabled]="busy">
          <option value="INSIDE">Inside station</option><option value="EDGE">At the boundary</option>
          <option value="POOR">Weak GPS</option><option value="OUTSIDE">Outside station</option>
        </select>
        <button class="secondary" [disabled]="busy" (click)="check(true)">Run demo</button>
      </div>
      @if(busy){<small>Checking the station…</small>}
      @if(error){<div role="alert">{{error}}</div>}
      @if(report;as r){
        <small>{{r.simulated?'Simulated location':'GPS reading'}} · Nearest station {{r.name}} ({{r.nearest}})</small>
        <trace-card [value]="r.trace"/>
      }
    </div>`
})
export class StationCheck {
  @Input({required:true}) station!:string;
  http=inject(HttpClient);
  busy=false;
  report?:Report;
  error='';
  scenario='INSIDE';
  private lastSource='';
  private closed=false;
  ngOnDestroy(){this.closed=true;}
  async check(demo:boolean){
    this.busy=true;this.error='';
    const source=demo?this.scenario:'GPS';
    const retry=this.lastSource===source && this.report?.trace.action==='RECHECK';
    this.report=undefined;
    try{
      const data=demo?{scenario:this.scenario}:{consent:true,fix:await locate()};
      if(this.closed)return;
      this.report=await firstValueFrom(this.http.post<Report>(api+'eligibility',{station:this.station,retry,...data}));
      this.lastSource=source;
    }catch(e){this.error=message(e);}finally{this.busy=false;}
  }
}

@Component({
  selector:'ticket-tools',
  imports:[TraceCard],
  templateUrl:'./travel.html'
})
export class TicketTools {
  @Input({required:true}) ticket!:string;
  @Input({required:true}) run!:number;
  @Input({required:true}) travelClass!:string;
  private http=inject(HttpClient);
  private get path(){return api+'tickets/'+this.ticket;}
  private closed=false;
  private deadline=0;
  private clock=setInterval(()=>this.tick(),500);
  private next?:ReturnType<typeof setTimeout>;
  private generation=0;
  qr?:Presentation;
  visible=false;
  seconds=0;
  rotating=false;
  qrMessage='';
  view?:Journey;
  busy=false;
  tracking=false;
  error='';

  @HostListener('document:visibilitychange')
  visibility(){
    if(document.hidden){this.pause();this.qr=undefined;}
    else if(this.visible) void this.refresh();
  }

  ngOnDestroy(){
    this.closed=true;
    this.pause();
    clearInterval(this.clock);
  }

  private tick(){
    if(!this.qr||this.closed)return;
    this.seconds=Math.max(0,Math.ceil((this.deadline-performance.now())/1000));
    if(!this.seconds){
      this.qr=undefined;
      if(this.visible&&!document.hidden&&!this.rotating)void this.refresh();
    }
  }

  toggleQr(){
    this.visible=!this.visible;
    this.qr=undefined; this.qrMessage='';
    if(this.visible)void this.refresh();
  }

  async refresh(){
    if(this.rotating)return;
    this.rotating=true; this.qrMessage='';this.qr=undefined;
    const started=performance.now();
    try{
      const data=await firstValueFrom(this.http.post<Presentation>(this.path+'/presentation',{}));
      if(this.closed||!this.visible||document.hidden)return;
      this.deadline=started+Date.parse(data.expiresAt)-Date.parse(data.serverTime);
      this.qr=data;
      this.seconds=Math.max(0,Math.ceil((this.deadline-performance.now())/1000));
    }catch(e){this.qrMessage=message(e);}
    finally{this.rotating=false;}
  }

  async test(){
    if(!this.qr||this.rotating)return;
    this.rotating=true;
    try{
      const result=await firstValueFrom(this.http.post<{passengers:number}>(api+'inspections?rehearsal=true',
        {token:this.qr.token,ticketId:this.ticket,runId:this.run,travelClass:this.travelClass}));
      this.qrMessage='Demo verification passed for '+result.passengers+' passenger(s). Code consumed. No boarding recorded.';
    }catch(e){this.qrMessage=message(e);}
    finally{this.rotating=false;this.qr=undefined;}
  }

  async open(){
    if(this.busy)return;
    this.busy=true;this.error='';
    try{this.view=await firstValueFrom(this.http.get<Journey>(this.path+'/journey'));}
    catch(e){this.error=message(e);}
    finally{this.busy=false;}
  }

  async start(simulation:boolean){
    if(this.busy)return;
    this.busy=true; this.error='';
    try{
      this.view=await firstValueFrom(this.http.post<Journey>(this.path+'/journey',{simulation,consent:!simulation}));
    }catch(e){this.error=message(e);return;}
    finally{this.busy=false;}
    if(!this.closed)void this.step();
  }

  pause(){
    this.generation++; this.tracking=false;
    clearTimeout(this.next);
  }

  async step(deviation=false){
    const session=this.view?.session;
    if(!session||this.busy||this.closed||document.hidden)return;
    const live=session.mode==='LIVE';
    this.tracking=live; this.busy=true; this.error='';
    const version=++this.generation;
    try{
      const fix=live?await locate():undefined;
      if(this.closed||version!==this.generation||document.hidden)return;
      const data=await firstValueFrom(this.http.post<Journey>(this.path+'/journey/observations',{id:session.id,fix,deviation}));
      if(this.closed||version!==this.generation)return;
      this.view=data;
      if(data.session?.state==='ARRIVED'){this.pause();return;}
      if(live) this.next=setTimeout(()=>void this.step(),(data.trace?.sampleSeconds??15)*1000);
    }catch(e){this.pause();this.error=message(e);}
    finally{this.busy=false;}
  }

  async stop(){
    const id=this.view?.session?.id;
    this.pause();this.error='';
    if(!id)return;
    try{
      await firstValueFrom(this.http.delete(this.path+'/journey/'+id));
      this.view=undefined;
    }catch(e){this.error=message(e);}
  }
}
