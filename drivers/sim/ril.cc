// libmsh_ril.z.so: the modem's side of HarmonyOS' radio interface layer (telephony_ril_adapter, HRilOps). The phone's real modem belongs to Android, so this one only tells what Android
// says about the card and the network (/dev/msh/sim, written by Net.java): the operator's name, the strength, the kind of network, roaming. Android tells an app neither the card's
// numbers nor lets it make calls or read messages: the numbers are visibly made up (all zeros), calls and messages are answered with "not supported".
#include <stdint.h>
#include <stddef.h>
#include <string.h>
#include <stdlib.h>
#include <stdio.h>
#include <fcntl.h>
#include <unistd.h>
#include <pthread.h>
#include <poll.h>
#include <sys/inotify.h>
#include <time.h>
extern "C" int HiLogPrint(int type,int level,unsigned domain,const char*tag,const char*fmt,...);
#define LOG(...) HiLogPrint(3,4,0xD001F07,"msh.sim",__VA_ARGS__)
struct Req{ int serial,request,slot; }; struct Info{ const Req*req; int notify,type,error,modem[2],ack; }; typedef void(*Tell)(int slot,Info,const uint8_t*,size_t);
struct Report{ Tell call,data,modem,network,sim,sms,rescue; void*timer; }; static const Report*R;
static void ok(Tell t,const Req*q,const void*d=0,size_t n=0){ t(q->slot,Info{q,0,0,0,{},0},(const uint8_t*)d,n); }
static void no(Tell t,const Req*q){ t(q->slot,Info{q,0,0,1,{},0},0,0); }
static void event(Tell t,int slot,int what,const void*d=0,size_t n=0){ t(slot,Info{0,what,1,0,{},0},(const uint8_t*)d,n); }
// ---- what Android says ----
struct Sim{ int state,level,type,roaming,zone; char sim[8],simname[64],net[8],netname[64]; bool operator==(const Sim&o)const{ return !memcmp(this,&o,sizeof o); } };
static Sim sim(int slot){ Sim s; memset(&s,0,sizeof s); s.zone=99999; char b[800]; int f=slot<0||slot>1?-1:open(slot?"/dev/msh/sim1":"/dev/msh/sim",O_RDONLY|O_CLOEXEC); if(f<0)return s; long n=read(f,b,sizeof b-1); close(f); if(n<=0)return s; b[n]=0;
  for(char*l=b;*l;){ char*e=strchr(l,'\n'); if(e)*e=0; char*v=strchr(l,'='); if(v){ *v++=0; auto is=[&](const char*k){ return !strcmp(l,k); }; if(is("state"))s.state=atoi(v); else if(is("level"))s.level=atoi(v); else if(is("type"))s.type=atoi(v); else if(is("roaming"))s.roaming=*v=='t'; else if(is("zone"))s.zone=atoi(v); else if(is("sim"))strncpy(s.sim,v,7); else if(is("net"))strncpy(s.net,v,7); else if(is("simname"))strncpy(s.simname,v,63); else if(is("netname"))strncpy(s.netname,v,63); } if(!e)break; l=e+1; }
  return s; }
static pthread_mutex_t mu=PTHREAD_MUTEX_INITIALIZER;
static int power[2]={1,1};                                                          // HarmonyOS' own aeroplane mode
static int get_power_locked(int slot){ return power[slot==1]; }
static bool power_on(int slot){ pthread_mutex_lock(&mu); int p=get_power_locked(slot); pthread_mutex_unlock(&mu); return p!=0; }
struct NetExt{ char dns2[20]; char ip6[48]; char ip6_gw[48]; int mtu,down_kbps,up_kbps,airplane; };
static NetExt net_ext(){
  NetExt x={}; x.mtu=1500; x.down_kbps=100000; x.up_kbps=50000;
  char b[600]; int f=open("/dev/msh/net_ext",O_RDONLY|O_CLOEXEC); if(f<0)return x;
  long n=read(f,b,sizeof b-1); close(f); if(n<=0)return x; b[n]=0;
  for(char*l=b;*l;){
    char*e=strchr(l,'\n'); if(e)*e=0;
    char*v=strchr(l,'=');
    if(v){
      *v++=0;
      if(!strcmp(l,"dns2"))strncpy(x.dns2,v,sizeof(x.dns2)-1);
      else if(!strcmp(l,"ip6"))strncpy(x.ip6,v,sizeof(x.ip6)-1);
      else if(!strcmp(l,"ip6_gw"))strncpy(x.ip6_gw,v,sizeof(x.ip6_gw)-1);
      else if(!strcmp(l,"mtu")){ int m=atoi(v); if(m>=576&&m<=9000)x.mtu=m; }
      else if(!strcmp(l,"down_kbps")){ int d=atoi(v); if(d>0)x.down_kbps=d; }
      else if(!strcmp(l,"up_kbps")){ int u=atoi(v); if(u>0)x.up_kbps=u; }
      else if(!strcmp(l,"airplane"))x.airplane=atoi(v)!=0;
    }
    if(!e)break; l=e+1;
  }
  return x;
}
static bool card(int slot,const Sim&s){ return (slot==0||slot==1)&&s.state==5&&strlen(s.sim)>=5; } static bool served(int slot,const Sim&s){ return card(slot,s)&&power_on(slot)&&!net_ext().airplane&&s.net[0]; }
static int tech(int t){ switch(t){ case 1: return 14; case 2: return 15; case 3: return 3; case 8: return 17; case 9: return 18; case 10: return 4; case 15: return 5; case 16: return 1; case 19: return 10; case 20: return 12; } return 9; }
// ---- the card ----
static void number(char*w,const char*start,int n,int slot){ int l=(int)strlen(start); for(int i=0;i<n;i++)w[i]=i<l?start[i]:'0'; w[n]=0; if(slot)w[n-1]='1'; }
static void getStatus(const Req*q){ struct{ int index,type,state; char*iccid; } c={}; static char ids[2][21]; char*id=ids[q->slot==1]; Sim s=sim(q->slot); if(card(q->slot,s)){ number(id,"8900",20,q->slot); c.type=2; c.state=1; c.iccid=id; } else c.state=0; ok(R->sim,q,&c,sizeof c); }
static void getImsi(const Req*q){ Sim s=sim(q->slot); if(!card(q->slot,s)){ no(R->sim,q); return; } char w[16]; number(w,s.sim,15,q->slot); ok(R->sim,q,w,15); }
/// The card's files, as few as HarmonyOS needs to name the operator; the others "not found".
static int file(int id,int slot,const Sim&s,uint8_t*b){ switch(id){ case 0x2fe2:{ char n[21]; number(n,"8900",20,slot); for(int i=0;i<10;i++)b[i]=(uint8_t)((n[2*i+1]-'0')<<4|(n[2*i]-'0')); return 10; } case 0x6fad: { size_t l=strlen(s.sim); b[0]=b[1]=b[2]=0; b[3]=(uint8_t)(l>=5?l-3:2); return 4; }
    case 0x6f38: memset(b,0,17); b[2]=4; b[4]=3; return 17; // service table: "has an operator name"
    case 0x6f46:{ memset(b,0xff,17); b[0]=0; const char*n=s.simname; bool plain=true; for(const char*p=n;*p;p++)if(*p<32||*p>=127)plain=false; if(!*n)return 0; if(plain){ for(int i=0;i<16&&n[i];i++)b[1+i]=(uint8_t)n[i]; return 17; } b[1]=0x80; int w=2; for(const uint8_t*p=(const uint8_t*)n;*p&&w+1<17;){ unsigned c=*p++; int k=c>=0xe0?2:c>=0xc0?1:0; if(k)c&=k==2?15:31; while(k--&&*p)c=c<<6|(*p++&63); b[w++]=(uint8_t)(c>>8); b[w++]=(uint8_t)c; } return 17; } } return 0; }
struct Io{ int command,file,p1,p2,p3; char*data,*path,*pin2; };
static void getIo(const Req*q,const Io*io,size_t){ struct{ int sw1,sw2; char*text; } r={0x6a,0x82,0}; uint8_t b[64]; char t[140]; Sim s=sim(q->slot); int n=io&&card(q->slot,s)?file(io->file,q->slot,s,b):0; r.text=t; t[0]=0;
  if(n&&(io->command==192||io->command==176)){ r.sw1=0x90; r.sw2=0; if(io->command==192){ uint8_t h[15]={0,0,0,(uint8_t)n,(uint8_t)(io->file>>8),(uint8_t)io->file,4,0,0,0,0,1,2,0,0}; n=15; memcpy(b,h,15); } else if(io->p3>0&&io->p3<n)n=io->p3; for(int i=0;i<n;i++)snprintf(t+2*i,3,"%02X",b[i]); } ok(R->sim,q,&r,sizeof r); }
static void zero(const Req*q){ int z=0; ok(R->sim,q,&z,4); } static void fine(const Req*q){ ok(R->sim,q); } static void primary(const Req*q){ zero(q); }
static void lockStatus(const Req*q,const void*,size_t){ zero(q); }
// ---- the network ----
static void signal(const Sim&s,int slot,int(&v)[16]){
  memset(v,0,sizeof v); if(!served(slot,s))return;
  // 对齐 UI 0..5 六档信号强度并补充近似 RSRP/RSRQ，避免第 5 格被截断
  static const int dbm[]={-125,-113,-107,-100,-90,-82};
  static const int rsrq[]={-18,-15,-13,-11,-9,-7};
  int lv=s.level<0?0:s.level>5?5:s.level;
  int d=dbm[lv],q=rsrq[lv],t=tech(s.type);
  if(t==12){ v[13]=d; v[14]=q; }
  else if(t==9||t==10){ v[9]=0; v[10]=d; v[11]=q; }
  else if(t==1||t==14||t==15)v[0]=d+5;
  else v[6]=d+4;
}
static void getSignal(const Req*q){ int v[16]; signal(sim(q->slot),q->slot,v); ok(R->network,q,v,sizeof v); }
static void reg(int(&r)[10],int kind,const Sim&s,int slot,bool answer){ memset(r,0,sizeof r); r[0]=kind; r[1]=answer; r[2]=2; bool on=served(slot,s); r[3]=on?s.roaming?5:1:0; r[4]=r[5]=on; r[6]=on?tech(s.type):0; }
static void getCs(const Req*q){ int r[10]; reg(r,1,sim(q->slot),q->slot,true); ok(R->network,q,r,sizeof r); } static void getPs(const Req*q){ int r[10]; reg(r,2,sim(q->slot),q->slot,true); ok(R->network,q,r,sizeof r); }
static void getOperator(const Req*q){ Sim s=sim(q->slot); const char*n[3]={"","",""}; if(served(q->slot,s)){ const char*alpha=s.netname[0]?s.netname:s.simname; n[0]=n[1]=alpha; n[2]=s.net; } ok(R->network,q,n,sizeof n); }
static void automatic(const Req*q){ int z=0; ok(R->network,q,&z,4); } static void preferred(const Req*q){ int z=41; ok(R->network,q,&z,4); } static void done(const Req*q){ ok(R->network,q); }
// ---- the modem ----
static void setPower(const Req*q,int on,int){ int val=on!=0; pthread_mutex_lock(&mu); if(q->slot==0||q->slot==1)power[q->slot]=val; else val=power[q->slot==1]; pthread_mutex_unlock(&mu); ok(R->modem,q); event(R->modem,q->slot,1501,&val,4); event(R->network,q->slot,1401); }
static void getPower(const Req*q){ pthread_mutex_lock(&mu); int val=power[q->slot==1]; pthread_mutex_unlock(&mu); ok(R->modem,q,&val,4); }
// what the app says about it (Identity.kt), a line "name=value" each
static void modemSays(const Req*q,const char*name,bool each,const char*none){ char b[512],k[16]; snprintf(k,sizeof k,each?"%s%d=":"%s=",name,q->slot==1); const char*v=none; int f=open("/dev/msh/modem",O_RDONLY|O_CLOEXEC); long n=f<0?0:read(f,b,sizeof b-1); if(f>=0)close(f); b[n>0?n:0]=0;
  for(char*l=b;*l;){ char*e=strchr(l,'\n'); if(e)*e=0; if(!strncmp(l,k,strlen(k))&&l[strlen(k)])v=l+strlen(k); if(!e)break; l=e+1; } ok(R->modem,q,v,strlen(v)+1); }
static void getImei(const Req*q){ modemSays(q,"imei",true,"000000000000000"); } static void getMeid(const Req*q){ modemSays(q,"meid",true,"00000000000000"); } static void getBaseband(const Req*q){ modemSays(q,"baseband",false,"unknown"); }
static void getImeiSv(const Req*q){ ok(R->modem,q,"01",3); }
static void voice(const Req*q){ struct{ int service,domain,roaming,sim,lock,mode; const char*modeName; int act; const char*actName; } v={}; Sim s=sim(q->slot); v.modeName=v.actName=""; if(served(q->slot,s)){ int t=tech(s.type); v.service=2; v.domain=3; v.roaming=s.roaming; v.sim=1; v.mode=t==12?8:t==9||t==10?6:3; v.modeName=t==12?"NR":t==9||t==10?"LTE":"WCDMA"; v.act=t==12?103:t==9||t==10?101:41; v.actName=v.modeName; } else v.sim=255; ok(R->modem,q,&v,sizeof v); }
// ---- mobile data ---- "rmnet0" of runtime/net.cc, whose data takes Android's way, with the address in run/net's words
struct Call{ int reason,retry,cid,active; const char*type,*port,*address,*dns,*dns2,*gateway; int mtu; const char*p1,*p2; int session; }; static int calls[2]; // bits: cid 1..
struct Where{ char ip[24],gw[20],dns[20],dns2[20]; int mtu; bool has6; };
static bool where(Where&w){
  memset(&w,0,sizeof w);
  FILE*f=fopen("/dev/msh/net","re"); if(!f)return false;
  unsigned a[4]={}; int k=fscanf(f,"%u %u %u %u",a,a+1,a+2,a+3); fclose(f);
  if(k!=4||!a[0])return false;
  auto t=[](char*o,unsigned v){ return sprintf(o,"%u.%u.%u.%u",v&255,v>>8&255,v>>16&255,v>>24); };
  int n=t(w.ip,a[0]); sprintf(w.ip+n,"/%u",a[1]>32?32:a[1]); t(w.gw,a[2]); t(w.dns,a[3]);
  NetExt ext=net_ext();
  // 仅在宿主存在真实 IPv6 默认网关时才上报 IPV4V6，避免鸿蒙网络管理因无网关 IPv6 判定连接受限
  strncpy(w.dns2,ext.dns2,sizeof(w.dns2)-1); w.mtu=ext.mtu; w.has6=ext.ip6[0]!=0&&ext.ip6_gw[0]!=0;
  return true;
}
static Call dataCall(int cid,const Where&w){ return Call{0,0,cid,1,w.has6?"IPV4V6":"IP","rmnet0",w.ip,w.dns,w.dns2,w.gw,w.mtu,"","",0}; }
static void connect(const Req*q,const void*){ Sim s=sim(q->slot); Where w; if(!served(q->slot,s)||!where(w)){ Call c={65535,-1,-1,0,"","","","","","",0,"","",0}; ok(R->data,q,&c,sizeof c); return; } int cid=1; pthread_mutex_lock(&mu); int&on=calls[q->slot==1]; while(cid<8&&on>>cid&1)cid++; on|=1<<cid; pthread_mutex_unlock(&mu); Call c=dataCall(cid,w); LOG("mobile data on (%s mtu=%d)",c.type,c.mtu); ok(R->data,q,&c,sizeof c); }
static void disconnect(const Req*q,const void*d){ int cid=d?*(const int*)d:0; if(cid>0&&cid<31){ pthread_mutex_lock(&mu); calls[q->slot==1]&=~(1<<cid); pthread_mutex_unlock(&mu); } ok(R->data,q); }
static void list(const Req*q){ Call c[8]; int n=0; Where w; if(where(w)){ pthread_mutex_lock(&mu); int mask=calls[q->slot==1]; pthread_mutex_unlock(&mu); for(int i=1;i<9;i++)if(mask>>i&1)c[n++]=dataCall(i,w); } ok(R->data,q,n?c:0,n*sizeof*c); }
static void dataFine(const Req*q){ ok(R->data,q); } static void speed(const Req*q){ NetExt ext=net_ext(); int k[4]={ext.down_kbps,ext.up_kbps,0,0}; ok(R->data,q,k,16); }
static void noCalls(const Req*q){ ok(R->call,q); }
// ---- changes ----
static void zone(const Sim&s){ if(s.zone==99999)return; time_t now=time(0); tm t; gmtime_r(&now,&t); char w[80]; snprintf(w,sizeof w,"%02d/%02d/%02d,%02d:%02d:%02d%c%02d,0",t.tm_year%100,t.tm_mon+1,t.tm_mday,t.tm_hour,t.tm_min,t.tm_sec,s.zone<0?'-':'+',abs(s.zone)/900); event(R->network,0,1403,w,strlen(w)+1); }
static void*watch(void*){
  Sim old[2]={sim(0),sim(1)};
  int old_air=net_ext().airplane;
  int infd=inotify_init1(IN_NONBLOCK|IN_CLOEXEC);
  int wd=infd>=0?inotify_add_watch(infd,"/dev/msh",IN_CLOSE_WRITE|IN_MOVED_TO|IN_CREATE):-1;
  struct timespec t0; clock_gettime(CLOCK_MONOTONIC,&t0);
  bool zoned=false;
  for(;;){
    if(infd>=0&&wd<0)wd=inotify_add_watch(infd,"/dev/msh",IN_CLOSE_WRITE|IN_MOVED_TO|IN_CREATE);
    if(wd>=0){
      struct timespec tn; clock_gettime(CLOCK_MONOTONIC,&tn);
      int ms=zoned?30000:((tn.tv_sec-t0.tv_sec)<30?(int)((30-(tn.tv_sec-t0.tv_sec))*1000):500);
      pollfd p={infd,POLLIN,0};
      if(poll(&p,1,ms)>0){ char drain[512]; while(read(infd,drain,sizeof drain)>0){} }
    } else sleep(zoned?10:2);
    struct timespec tn; clock_gettime(CLOCK_MONOTONIC,&tn);
    if(!zoned&&tn.tv_sec-t0.tv_sec>=30){ zoned=true; zone(sim(0)); }
    int cur_air=net_ext().airplane;
    bool air_changed=cur_air!=old_air;
    old_air=cur_air;
    for(int k=0;k<2;k++){
      Sim s=sim(k);
      if(!air_changed&&s==old[k])continue;
      Sim o=old[k]; old[k]=s;
      if(card(k,s)!=card(k,o)||strcmp(s.sim,o.sim)||strcmp(s.simname,o.simname)){ LOG("card %d changed",k+1); event(R->sim,k,1201); }
      if(air_changed||strcmp(s.net,o.net)||strcmp(s.netname,o.netname)||s.type!=o.type||s.roaming!=o.roaming||served(k,s)!=served(k,o)){ event(R->network,k,1401); int r[10]; reg(r,2,s,k,false); event(R->network,k,1406,r,sizeof r); }
      if(air_changed||s.level!=o.level||s.type!=o.type||served(k,s)!=served(k,o)){ int v[16]; signal(s,k,v); event(R->network,k,1402,v,sizeof v); }
      if(!k&&s.zone!=o.zone)zone(s);
    }
  }
  return 0;
}
// ---- the tables ---- by place, as in hril_vendor_*_defs.h; what is empty is answered by HarmonyOS itself with "not supported"
static void*callOps[43],*simOps[31],*smsOps[18],*dataOps[19],*networkOps[20],*modemOps[8]; struct Ops{ int version; void**call,**sim,**sms,**data,**network,**modem,**rescue; };
extern "C" __attribute__((visibility("default"))) const Ops*RilInitOps(const Report*r){ static const Ops ops={0,callOps,simOps,smsOps,dataOps,networkOps,modemOps,0}; if(!r)return 0; R=r; auto set=[](void**t,int i,auto f){ t[i]=(void*)f; };
  set(callOps,0,noCalls); set(simOps,0,getStatus); set(simOps,1,getIo); set(simOps,2,getImsi); set(simOps,3,lockStatus); set(simOps,12,fine); set(simOps,17,zero); set(simOps,26,fine); set(simOps,27,fine); set(simOps,28,primary); set(simOps,29,fine);
  for(int k[]={0,5,6,7,8,9,11};int i:k)set(dataOps,i,dataFine); set(dataOps,1,connect); set(dataOps,2,disconnect); set(dataOps,3,list); set(dataOps,10,speed); set(dataOps,12,connect); set(dataOps,18,connect);
  set(networkOps,1,getSignal); set(networkOps,2,getCs); set(networkOps,3,getPs); set(networkOps,4,getOperator); set(networkOps,8,automatic); set(networkOps,10,preferred); for(int k[]={9,11,13,14,15,17};int i:k)set(networkOps,i,done); set(modemOps,0,setPower); set(modemOps,1,getPower); set(modemOps,2,getImei); set(modemOps,3,getImeiSv); set(modemOps,4,getMeid); set(modemOps,5,voice); set(modemOps,6,getBaseband);
  pthread_t t; if(!pthread_create(&t,0,watch,0))pthread_detach(t); LOG("the modem that Android runs"); return &ops; }
