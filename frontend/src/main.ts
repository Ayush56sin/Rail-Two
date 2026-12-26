import {Component, inject} from '@angular/core';
import {bootstrapApplication} from '@angular/platform-browser';
import {HttpClient, HttpErrorResponse, provideHttpClient} from '@angular/common/http';
import {FormsModule} from '@angular/forms';
import {StationCheck,TicketTools,Inspector,locate} from './travel';
import {stationDistances} from './nearby';
import {Admin,Assistant,Lab,Answer} from './intelligence';
import {DatePipe, CurrencyPipe} from '@angular/common';
import {Subscription, firstValueFrom} from 'rxjs';

interface Station { code:string; name:string; lat:number; lon:number }
interface Ride {
  runId:number; board:number; alight:number; available:number|null; paise:number;
  name:string; product:string; origin:string; destination:string;
  departure:string; arrival:string; travelClass:string;
}
interface Trip { legs:Ride[]; minutes:number; paise:number }
interface Profile {name:string; age:number; preference:string; assistance:string}
interface Passenger {id:string; profile:Profile}
interface Entry {id:string; name:string; number:number; state:string; seat:string|null}
interface Leg {ride:Ride; riders:Entry[]; pnr:string|null; ticket:string|null}
interface Booking {
  order:{id:string;state:string;createdAt:string;total:number;refunded:number;holdUntil:string};
  legs:Leg[];serverTime:string;
}
type Page='search'|'login'|'profiles'|'history'|'checkout'|'receipt'|'inspection'|'lab'|'assist'|'admin'|'staff';
const api='/api/v1/';

function localDay(offset:number) {
  return new Date(Date.now()+19800000+offset*86400000).toISOString().slice(0,10);
}

@Component({
  selector:'loco-app',
  imports:[FormsModule, DatePipe, CurrencyPipe,StationCheck,TicketTools,Inspector,Admin,Assistant,Lab],
  templateUrl:'./app.html'
})
class App {
  private http = inject(HttpClient);
  private pending?:Subscription;
  today=localDay(0);
  date=localDay(1);
  from='BVI';
  to='PUNE';
  stations:Station[]=[];
  readonly popular=[
    ['CSMT','PUNE','Mumbai','Pune'],['NDLS','JP','New Delhi','Jaipur'],
    ['SBC','MAS','Bengaluru','Chennai'],['HWH','PURI','Howrah','Puri']
  ];
  readonly aliases:Record<string,string>={
    SBC:'bangalore',CSMT:'bombay cst mumbai',HWH:'calcutta',MAS:'madras',SC:'hyderabad',
    TVC:'trivandrum',BSB:'banaras kashi',PRYJ:'allahabad',VSKP:'vizag',GGN:'gurgaon',
    ERS:'cochin',MAJN:'mangalore',CLT:'calicut',BRC:'baroda',MYS:'mysore',BGM:'belgaum'
  };
  picking:'from'|'to'='from';
  distances?:Map<string,number>;
  locating=false;
  locationMessage='';
  private locationRequest=0;
  resetLocation(){
    this.locationRequest++;
    this.distances=undefined;
    this.locating=false;
    this.locationMessage='';
  }
  async nearby(dialog:HTMLDialogElement){
    this.resetLocation();
    const request=this.locationRequest;
    this.locating=true;
    try{
      const fix=await locate();
      if(request!==this.locationRequest||!dialog.open)return;
      this.distances=stationDistances(this.stations,fix);
      this.query='';
      dialog.querySelector('.choices')?.scrollTo(0,0);
      this.locationMessage='Closest first · Approximate straight-line distances';
    }catch{
      if(request===this.locationRequest)this.locationMessage='Location unavailable. Search by city or station code.';
    }finally{
      if(request===this.locationRequest)this.locating=false;
    }
  }
  query='';
  get matches(){
    const q=this.query.trim().toLowerCase();
    const rank=(s:Station)=>s.code.toLowerCase()===q?0:s.name.toLowerCase().startsWith(q)?1:2;
    return this.stations.filter(s=>s.code!==(this.picking==='from'?this.to:this.from)
      && (s.name+' '+s.code+' '+(this.aliases[s.code]||'')).toLowerCase().includes(q))
      .sort((a,b)=>rank(a)-rank(b) || (this.distances?.get(a.code)??0)-(this.distances?.get(b.code)??0));
  }
  station(code:string){return this.stations.find(s=>s.code===code)?.name||code;}
  pick(side:'from'|'to',dialog:HTMLDialogElement){
    this.resetLocation();
    this.picking=side;this.query='';dialog.showModal();
    dialog.querySelector('input')?.focus();
    dialog.querySelector('.choices')?.scrollTo(0,0);
  }
  choose(code:string,dialog:HTMLDialogElement){
    this[this.picking]=code;dialog.close();this.clear();
  }
  tomorrow=localDay(1);
  lastDay=localDay(60);
  searched=false;
  direct=false;
  get visibleTrips(){return this.direct?this.trips.filter(t=>t.legs.length===1):this.trips;}
  quick(pair:string[]){
    [this.from,this.to]=pair;
    this.search();
  }
  trips:Trip[]=[];
  status='Loading stations…';
  busy=false;
  sortedBy='duration';

  page:Page='search';
  signedIn=false;
  operator=false;
  staffCode='';
  working=false;
  error='';
  phone='';
  password='';
  code='';
  otp?:{challenge:string;demoCode:string};
  chosen?:Trip;
  people:Passenger[]=[];
  selected:string[]=[];
  editId='';
  editing=false;
  profile=this.blank();
  bookings:Booking[]=[];
  current?:Booking;
  cancelling=false;
  removeIds:string[]=[];
  private holdKey='';
  private offset=0;
  now=Date.now();
  private timer=setInterval(()=>{
    this.now=Date.now()+this.offset;
    if(this.page==='receipt' && this.current?.order.state==='HELD' && !this.seconds && !this.working) {
      const id=this.current.order.id;
      this.current.order.state='EXPIRED';
      this.run(async()=>this.show(await this.get<Booking>('bookings/'+id)));
    }
  },1000);

  constructor(){
    this.load();
    this.run(async()=>{
      const session=await this.get<{signedIn:boolean;operator:boolean}>('auth/session');
      this.signedIn=session.signedIn;
      this.operator=session.operator;
      if(this.operator)this.page='admin';
    });
  }
  ngOnDestroy(){clearInterval(this.timer);}
  private get<T>(url:string){return firstValueFrom(this.http.get<T>(api+url));}
  private post<T>(url:string,data:unknown,headers:Record<string,string>={}){
    return firstValueFrom(this.http.post<T>(api+url,data,{headers}));
  }
  private async run(work:()=>Promise<void>){
    if(this.working) return;
    this.working=true;
    this.error='';
    try{await work();}
    catch(e){
      const err=e as HttpErrorResponse;
      if(err.status===401 && this.page!=='login'&&this.page!=='staff'){
        this.resetAccount();
        this.page='login';
        this.error='Your session ended. Sign in again.';
      } else {
        this.error=err.error?.detail || (err.status===403?'Reload the page and try again.':
          'Unable to complete the request. Check your connection and try again.');
      }
    } finally{this.working=false;}
  }
  private resetAccount(){
    this.operator=false;this.staffCode='';
    this.signedIn=false;
    this.people=[]; this.selected=[]; this.current=undefined; this.bookings=[];
    this.phone=''; this.password=''; this.otp=undefined; this.code='';
    this.profile=this.blank(); this.editId=''; this.editing=false; this.holdKey='';
  }
  private returnToBookings=false;
  myTrips(){
    if(this.signedIn){this.go('history');return;}
    this.chosen=undefined;
    this.go('login');
    this.returnToBookings=true;
  }
  go(page:Page){
    if(this.working) return;
    this.returnToBookings=false;
    if(page!=='login'&&page!=='checkout')this.chosen=undefined;
    if(page!=='staff')this.staffCode='';
    this.error=''; this.page=page; this.editing=false; this.cancelling=false;
    window.scrollTo(0,0);
    if(page==='search'){
      this.chosen=undefined; this.selected=[]; this.clear();
    }
    if(page==='history') this.run(async()=>{this.bookings=await this.get<Booking[]>('bookings');});
    if(page==='profiles'||page==='checkout') this.run(()=>this.loadPeople());
  }
  enterStaff(){
    this.run(async()=>{
      const data=await this.post<{operator:boolean}>('auth/operator',{code:this.staffCode.trim()});
      this.resetAccount();this.chosen=undefined;
      this.signedIn=true;this.operator=data.operator;this.page='admin';
    });
  }
  follow(answer:Answer){
    if(answer.booking){
      this.run(async()=>this.show(await this.get<Booking>('bookings/'+answer.booking)));
    }else if(answer.from&&answer.to&&answer.date){
      this.from=answer.from;this.to=answer.to;this.date=answer.date;
      this.sortedBy=answer.text.startsWith('Lowest fare')?'price':'duration';
      this.go('search');
      this.search();
    }
  }
  start(trip:Trip){
    this.chosen=trip; this.selected=[]; this.holdKey='';
    this.go(this.signedIn?'checkout':'login');
  }
  login(){
    this.run(async()=>{
      const mobile={phone:this.phone};
      if(!this.otp){
        this.otp=await this.post('auth/otp',mobile);
        return;
      }
      await this.post('auth/verify',{mobile,password:this.password,challenge:this.otp.challenge,code:this.code});
      this.signedIn=true; this.password=''; this.otp=undefined; this.code='';
      if(this.returnToBookings){
        this.returnToBookings=false;
        this.page='history';
        this.bookings=await this.get<Booking[]>('bookings');
        return;
      }
      this.page=this.chosen?'checkout':'profiles';
      await this.loadPeople();
    });
  }
  logout(){
    this.run(async()=>{
      await this.post('auth/logout',{});
      this.resetAccount(); this.chosen=undefined; this.page='search'; this.search();
    });
  }
  blank():Profile{return {name:'',age:25,preference:'ANY',assistance:''};}
  async loadPeople(){
    this.people=await this.get<Passenger[]>('passengers');
    this.selected=this.selected.filter(id=>this.people.some(p=>p.id===id));
    if(!this.people.length) this.edit();
  }
  edit(p?:Passenger){
    this.editId=p?.id??''; this.profile=p?{...p.profile}:this.blank(); this.editing=true;
  }
  save(){
    this.run(async()=>{
      this.profile.name=this.profile.name.trim();
      if(this.editId) await firstValueFrom(this.http.put(api+'passengers/'+this.editId,this.profile));
      else {
        const created=await this.post<Passenger>('passengers',this.profile);
        if(this.page==='checkout' && this.selected.length<6) this.toggle(this.selected,created.id);
      }
      this.editing=false; await this.loadPeople();
    });
  }
  remove(p:Passenger){
    if(!confirm('Remove '+p.profile.name+' from saved passengers? Existing tickets will be kept.')) return;
    this.run(async()=>{
      await firstValueFrom(this.http.delete(api+'passengers/'+p.id));
      await this.loadPeople();
    });
  }
  toggle(ids:string[],id:string){
    if(ids.includes(id)) ids.splice(ids.indexOf(id),1); else ids.push(id);
    this.holdKey='';
  }
  capacity(t:Trip){return Math.min(...t.legs.map(r=>r.available??Infinity));}
  active(l:Leg){return l.riders.some(r=>r.state==='CONFIRMED');}
  hold(){
    const t=this.chosen!;
    this.holdKey ||= crypto.randomUUID();
    this.run(async()=>{
      const data={from:this.from,to:this.to,date:this.date,legs:t.legs,passengers:this.selected,total:this.selected.length*t.paise};
      this.show(await this.post<Booking>('bookings',data,{'Idempotency-Key':this.holdKey}));
    });
  }
  show(b:Booking){
    this.current=b;
    this.offset=Date.parse(b.serverTime)-Date.now();
    this.now=Date.now()+this.offset;
    this.page='receipt'; this.chosen=undefined; this.cancelling=false; this.removeIds=[];
    this.error=''; window.scrollTo(0,0);
  }
  open(b:Booking){
    this.run(async()=>this.show(await this.get<Booking>('bookings/'+b.order.id)));
  }
  get seconds(){return Math.max(0,Math.ceil((Date.parse(this.current!.order.holdUntil)-this.now)/1000));}
  get countdown(){return Math.floor(this.seconds/60)+':'+String(this.seconds%60).padStart(2,'0');}
  pay(success:boolean){
    this.run(async()=>this.show(await this.post<Booking>('bookings/'+this.current!.order.id+'/pay?success='+success,{})));
  }
  cancel(){
    this.run(async()=>this.show(await this.post<Booking>('bookings/'+this.current!.order.id+'/cancel',this.removeIds)));
  }
  future(l:Leg){return Date.parse(l.ride.departure)>this.now;}
  get refund(){
    return this.current!.legs.reduce((sum,l)=>sum+l.ride.paise*l.riders.filter(r=>this.removeIds.includes(r.id)).length,0);
  }
  print(){window.print();}
  state(s:string){return s.replaceAll('_',' ').toLowerCase();}

  load(){
    this.http.get<Station[]>('/api/v1/stations').subscribe({
      next: data => {
        this.stations=data;
        if(data.length) this.clear();
        else this.status='No stations available. Check the demo profile.';
      },
      error:()=>this.status='Could not reach the station directory. Check the API and retry.'
    });
  }

  clear(){
    this.pending?.unsubscribe();
    this.searched=false;
    this.direct=false;
    this.busy=false;
    this.trips=[];
    this.status=this.from===this.to?'Choose two different stations.':'Search to see updated journeys.';
  }

  swap(){
    [this.from,this.to]=[this.to,this.from];
    this.clear();
  }

  search(){
    this.clear();
    if(this.from===this.to || !this.date || this.date<this.today || this.date>this.lastDay) {
      this.status='Choose different stations and a date within the next 60 days.';
      this.searched=true;
      return;
    }
    this.searched=true;
    this.busy=true;
    this.status='Checking connections…';
    this.pending=this.http.get<Trip[]>('/api/v1/trips',{params:{from:this.from,to:this.to,date:this.date}})
      .subscribe({
        next: data=>{
          this.busy=false;
          this.trips=data;
          this.sort();
          this.status=data.length ? data.length+' journey options' : 'No departures found. Try another date or one of the routes below.';
        },
        error:()=>{this.busy=false; this.status='Search failed. Check your date and connection, then retry.';}
      });
  }

  sort(){
    this.trips.sort((a,b)=>this.sortedBy==='price'?a.paise-b.paise:a.minutes-b.minutes);
  }

  duration(m:number){return Math.floor(m/60)+'h '+m%60+'m';}
}
bootstrapApplication(App,{providers:[provideHttpClient()]});
