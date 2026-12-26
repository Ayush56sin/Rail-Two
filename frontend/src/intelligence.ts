import {Component,EventEmitter,Output,inject} from '@angular/core';
import {FormsModule} from '@angular/forms';
import {CurrencyPipe,DatePipe,DecimalPipe,PercentPipe} from '@angular/common';
import {HttpClient,HttpErrorResponse} from '@angular/common/http';
import {firstValueFrom} from 'rxjs';

const api='/api/v1/';
const failure=(e:unknown)=>e instanceof HttpErrorResponse?
    e.error?.detail || (e.status===403||e.status===401?'Access denied. Check your session.':'Request failed. Try again.'):
    'Unable to reach LOCO.';

export interface Answer {tool:string;text:string;from:string|null;to:string|null;date:string|null;booking:string|null}
@Component({
  selector:'loco-assist',imports:[FormsModule],
  template:`
  <div class="workhead">
    <p>PASSENGER HELP</p><h1>LOCO Assist</h1>
    <div>Ask about demo trains, fares or your tickets. Times are in IST.</div>
  </div>
  <div class="panel assistant">
    <div class="actions suggestions">
      @for(q of prompts;track q){<button class="secondary" [disabled]="busy" (click)="ask(q)">{{q}}</button>}
    </div>
    <div aria-live="polite">
      @for(turn of turns;track turn){
        <div class="question">{{turn.question}}</div>
        <div class="answer">
          <p>{{turn.answer.tool}}</p>
          <div>{{turn.answer.text}}</div>
          @if(turn.answer.from){<button (click)="navigate.emit(turn.answer)">View journeys →</button>}
          @if(turn.answer.booking){<button (click)="navigate.emit(turn.answer)">Open booking →</button>}
        </div>
      }
      @if(busy){<small>Looking up your request…</small>}
      @if(error){<div role="alert">{{error}}</div>}
    </div>
    <form (ngSubmit)="ask(query)">
      <label>Your question<input [(ngModel)]="query" name="question" placeholder="Cheapest Borivali to Pune tomorrow" maxlength="240" required></label>
      <button [disabled]="!query.trim()||busy">Ask →</button>
    </form>
    <small>Uses LOCO data only. Use station names or codes and today, tomorrow or YYYY-MM-DD. Sign in for personal results.</small>
  </div>`
})
export class Assistant {
  private http=inject(HttpClient);
  @Output() navigate=new EventEmitter<Answer>();
  prompts=['Cheapest Borivali to Pune tomorrow','Fastest Dadar to Surat tomorrow','List stations','My latest booking','How do I show my QR?'];
  turns:{question:string;answer:Answer}[]=[];
  query='';busy=false;error='';
  async ask(question:string){
    if(this.busy||!question.trim())return;
    this.busy=true;this.error='';
    try{
      const answer=await firstValueFrom(this.http.post<Answer>(api+'assist',{question}));
      this.turns=[...this.turns.slice(-4),{question,answer}];
      this.query='';
    }catch(e){this.error=failure(e);}finally{this.busy=false;}
  }
}

interface Metrics {tp:number;fp:number;fn:number;tn:number;precision:number;recall:number;f1:number;falseAlarm:number}
interface Analysis {
  report:{version:string;training:number;validation:number;testing:number;auc:number;threshold:number;activeThreshold:number;model:Metrics;baseline:Metrics};
  prediction:{score:number;action:string;factors:{name:string;contribution:number}[]};
}

@Component({
  selector:'security-lab',imports:[FormsModule,DecimalPipe,PercentPipe],
  templateUrl:'./lab.html'
})
export class Lab {
  private http=inject(HttpClient);
  readonly inputs=[
    {key:'attempts',label:'Bookings · 15 min',min:0,max:15},
    {key:'declines',label:'Payment declines · 24 h',min:0,max:10},
    {key:'cancellations',label:'Cancellations · 24 h',min:0,max:10},
    {key:'logins',label:'Sign-ins · 24 h',min:0,max:12},
    {key:'passengers',label:'Passengers',min:1,max:6}
  ];
  readonly samples=[
    {name:'Commuter',values:[1,0,0,1,1]},
    {name:'Family trip',values:[3,1,0,2,6]},
    {name:'Rapid retries',values:[10,5,2,6,3]}
  ];
  features:Record<string,number>={};
  threshold=0;error='';result?:Analysis;
  private request=0;
  ngOnInit(){this.sample(this.samples[0].values);}
  sample(values:number[]){
    this.inputs.forEach((field,i)=>this.features[field.key]=values[i]);
    this.evaluate();
  }
  async evaluate(){
    const id=++this.request;
    this.error='';
    try{
      const result=await firstValueFrom(this.http.post<Analysis>(api+'lab/evaluate',
        {features:{...this.features},threshold:this.threshold||null}));
      if(this.request===id){
        this.result=result;
        this.threshold=Math.round(result.report.threshold*100);
      }
    }catch(e){if(this.request===id){this.error=failure(e);this.result=undefined;}}
  }
}

interface Train {id:number;service:string;name:string;line:string;product:string;status:string;departure:string;origin:string;destination:string;confirmed:number;held:number}
interface Review {id:string;createdAt:string;risk:number;reason:string}
interface Board {
  date:string;summary:{orders:number;paid:number;held:number;gross:number;refunded:number;riders:number;stations:number;activeJourneys:number};
  trains:Train[];
  signals:{scored:number;flagged:number;pending:number;traceChecks:number;traceWarnings:number;averageMicros:number};
  cases:Review[];
  changes:{createdAt:string;entity:string;ref:string;action:string;reason:string}[];
}

@Component({
  selector:'rail-admin',imports:[FormsModule,CurrencyPipe,DatePipe,DecimalPipe,PercentPipe],
  templateUrl:'./admin.html'
})
export class Admin {
  private http=inject(HttpClient);
  board?:Board;
  busy=false;error='';notice='';
  day=new Date(Date.now()+86400000+19800000).toISOString().slice(0,10);
  selected?:{path:string;label:string;payload:Record<string,string>};
  reason='';
  ngOnInit(){this.refresh();}
  async refresh(){
    if(!this.day||this.busy)return;
    this.error='';this.selected=undefined;this.busy=true;
    try{
      this.board=await firstValueFrom(this.http.get<Board>(api+'admin',{params:{date:this.day}}));
    }catch(e){this.error=failure(e);this.board=undefined;}finally{this.busy=false;}
  }
  sales(t:Train){
    this.reason='';this.notice='';
    const status=t.status==='OPEN'?'CLOSED':'OPEN';
    this.selected={path:'runs/'+t.id,label:(status==='CLOSED'?'Pause':'Resume')+' new sales for '+t.name+' on '+this.day,payload:{status}};
  }
  resolve(c:Review,outcome:string){
    this.reason='';this.notice='';
    this.selected={path:'reviews/'+c.id,label:(outcome==='DISMISSED'?'Dismiss':'Close after investigation')+' · '+c.id.slice(0,8),payload:{outcome}};
  }
  async confirm(){
    if(!this.selected||!this.reason.trim()||this.busy)return;
    this.busy=true;this.error='';
    try{
      await firstValueFrom(this.http.post(api+'admin/'+this.selected.path,{...this.selected.payload,reason:this.reason}));
      this.notice='Change recorded in the audit log.';
    }catch(e){this.error=failure(e);return;}finally{this.busy=false;this.selected=undefined;}
    await this.refresh();
  }
  departed(t:Train){return Date.parse(t.departure)<=Date.now();}
}
