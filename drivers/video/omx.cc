// Video: replaces the vendor's libOMX_Core.z.so. A standard OpenMAX IL 1.1 core with one component per codec; the bitstream goes to Android's codecs (native/screen.cc, protocol/video.h)
// and pictures arrive directly in the shared screen buffers. Codecs we do not have are reported missing, so that the system uses its own software.
#include "link.h"
#include "ohos.h"
#include <stdarg.h>
#define LOG(l,...) HiLogPrint(3,l,0xD001400,"mshvideo",__VA_ARGS__)
typedef int64_t i64;
#include "video.h"
enum : u32 { OK=0, BadName=0x80001003, BadParam=0x80001005, NotImpl=0x80001006, NoRes=0x80001000, BadIndex=0x8000101A, NoMore=0x8000100E, BadState=0x80001018 };
enum { Loaded=1, Idle=2, Executing=3, Pause=4 }; enum { cState, cFlush, cDisable, cEnable }; enum { evDone, evError, evMark, evPort }; enum { fEOS=1, fCORRUPT=8, fSYNC=0x20, fCONFIG=0x80 };
struct Hdr { u32 size,ver; u8*buf; u32 alloc,filled,off; void*app,*plat,*inpriv,*outpriv,*mark,*markdata; u32 tick; i64 ts; u32 flags,outport,inport; }; static_assert(sizeof(Hdr)==112);
struct PortDef { u32 size,ver,port,dir,count,mincount,bufsize,enabled,populated,domain; const char*mime; void*native; u32 w,h; int stride; u32 slice,bitrate,rate,conceal,coding,color; void*win; u32 contiguous,align; }; static_assert(sizeof(PortDef)==112);
struct Comp; struct Calls { u32(*event)(Comp*,void*,u32,u32,u32,void*); u32(*emptied)(Comp*,void*,Hdr*); u32(*filled)(Comp*,void*,Hdr*); };
struct Table { u32 size,ver; void*priv,*app; u32(*version)(Comp*,char*,u32*,u32*,void*); u32(*command)(Comp*,u32,u32,void*); u32(*getp)(Comp*,u32,void*); u32(*setp)(Comp*,u32,const void*); u32(*getc)(Comp*,u32,void*); u32(*setc)(Comp*,u32,const void*); u32(*ext)(Comp*,const char*,u32*); u32(*state)(Comp*,u32*); u32(*tunnel)(Comp*,u32,void*,u32,void*);
  u32(*use)(Comp*,Hdr**,u32,void*,u32,u8*); u32(*alloc)(Comp*,Hdr**,u32,void*,u32); u32(*free_)(Comp*,u32,Hdr*); u32(*empty)(Comp*,Hdr*); u32(*fill)(Comp*,Hdr*); u32(*calls)(Comp*,Calls*,void*); u32(*deinit)(Comp*); u32(*egl)(Comp*,Hdr**,u32,void*,void*); u32(*role)(Comp*,u8*,u32); };
struct Kind { const char*name,*role; int codec,coding; bool enc; }; static const Kind kinds[]={ {"OMX.hisi.video.decoder.hevc","video_decoder.hevc",1,0,false}, {"OMX.hisi.video.decoder.avc","video_decoder.avc",0,7,false},
  {"OMX.hisi.video.encoder.hevc","video_encoder.hevc",1,0,true}, {"OMX.hisi.video.encoder.avc","video_encoder.avc",0,7,true},
};
struct Dyn { int type; BufferHandle*b; }; // a picture to encode: the buffer changes each time
template<class T,int N> struct Ring { T v[N]; u32 h=0,t=0; bool empty()const{ return h==t; } u32 n()const{ return h-t; } bool put(T x){ if(h-t==N)return false; v[h++%N]=x; return true; } T get(){ return v[t++%N]; } };
struct Cmd { u32 c,p; }; struct Ans { int status,ready,inflight; u32 w,h; int pad; i64 pts; };
enum { PHONE=1 };
static u32 next_id=1;
struct Comp:Table { const Kind*k; u32 id; pthread_mutex_t m=PTHREAD_MUTEX_INITIALIZER; pthread_cond_t cv; pthread_t th; bool stop=false; Calls cb{}; int st=Loaded,want=Loaded; PortDef port[2]; u32 have[2]={0,0}; bool changing=false,eos_in=false,eos_out=false,broken=false; Ring<Cmd,64> cmds; Ring<Hdr*,64> in,out; int ready=0,inflight=0; u32 crop[2]={0,0}; u64 nin=0,nout=0;
  // making films: what the system asked for, and the times of the pictures inside (the chip gets microseconds, the system may count in nanoseconds)
  u32 bitrate=10000000,control=1,gop=60,aspects=0; bool set=false,key=false,even=false; u32 kept[8][64]; u32 nkept=0; Ring<i64,128> times;
  bool encoder(){ VMsg q; memset(&q,0,sizeof q); q.op=V_SET; q.w=(int)port[0].w; q.h=(int)port[0].h; q.color=port[0].color; q.size=bitrate; q.uv=port[0].rate; q.stride=(int)gop; q.wait=(int)control; q.ready=(int)aspects; q.flags=key; key=false; set=true; return v.ask(q)&&q.status>=0; }
  // The system counts in nanoseconds or in microseconds, from the start of the machine or of the film, and does not say which. Pictures of one film are never a second apart, so a step of a million is nanoseconds
  i64 t0=0,t1=0; int unit=0; i64 micros(i64 t){ if(!unit){ t0=t1=t; unit=1; } if(unit==1&&t-t1>=1000000)unit=1000; t1=t; return (t-t0)/unit; }
  // one step of an encoder with m held: true when something was done
  bool film(){ if(!set&&!in.empty()){ Hdr*h=in.v[in.t%64]; BufferHandle*b=h->filled?((Dyn*)(h->buf+h->off))->b:nullptr; if(b)port[0].color=(u32)b->format; } // what comes counts: HarmonyOS says NV12 and sends ten-bit pictures
    if(!set&&in.empty())return false; if(!set||key){ pthread_mutex_unlock(&m); if(!encoder())LOG(6,"no encoder"); pthread_mutex_lock(&m); }
    if(!in.empty()&&!eos_in&&times.n()<100){ Hdr*h=in.v[in.t%64]; pthread_mutex_unlock(&m); int st=0; if(h->filled){ auto*d=(Dyn*)(h->buf+h->off); BufferHandle*b=d->b; if(!once){ once=true; LOG(4,"first picture of a film: %{public}u bytes, type %{public}d, format %{public}d, time %{public}lld",h->filled,d->type,b?b->format:-1,(long long)h->ts); } VMsg q; memset(&q,0,sizeof q); q.op=V_IN; if(b&&b->fd>=0){ q.color=(u32)b->format; q.w=b->width; q.h=b->height; q.stride=b->stride; q.uv=(u64)b->stride*((b->height+1)&~1); q.size=(u64)b->size; q.pts=micros(h->ts); st=v.ask(q,b->fd)?q.status:-1; } else st=-1; if(st<0)LOG(6,"a picture was not taken: format %{public}d, %{public}d",b?b->format:-1,q.err); } pthread_mutex_lock(&m); if(st==VS_BUSY){ if(times.empty()){ nap(); return true; } } else { in.get(); if(h->flags&fEOS)eos_in=true; if(h->filled&&!st)times.put(h->ts); nin++; h->filled=0; pthread_mutex_unlock(&m); done(0,h); if(st<0&&!broken){ broken=true; event(evError,NoRes,0); } pthread_mutex_lock(&m); return true; } }
    if(!out.empty()&&!eos_out&&(!times.empty()||eos_in)){ Hdr*h=out.v[out.t%64]; pthread_mutex_unlock(&m); VMsg q; memset(&q,0,sizeof q); q.op=V_OUT; q.eos=eos_in; q.wait=in.empty(); int st=v.ask(q)?q.status:-1; if(st==VS_PIC&&q.size>h->alloc)st=-1; if(st==VS_PIC){ memcpy(h->buf,v.m,q.size); h->filled=(u32)q.size; h->flags=0x10|(q.flags&1?fSYNC:0)|(q.flags&2?fCONFIG:0); } else if(st==VS_END){ h->filled=0; h->flags=fEOS; } h->off=0; pthread_mutex_lock(&m);
      if(st==VS_PIC||st==VS_END){ out.get(); h->ts=0; if(st==VS_PIC&&!(q.flags&2)&&!times.empty())h->ts=times.get(); if(st==VS_END){ eos_out=true; LOG(4,"end of the film: %{public}u in, %{public}u out",(u32)nin,(u32)nout); } else if(!nout++)LOG(4,"first bytes of a film: %{public}u",h->filled); pthread_mutex_unlock(&m); done(1,h); pthread_mutex_lock(&m); return true; }
      if(st<0){ LOG(6,"encoding failed: %{public}d",q.err); broken=true; pthread_mutex_unlock(&m); event(evError,NoRes,0); pthread_mutex_lock(&m); } else nap(); return true; }
    return false; }
  bool once=false; Vid v; Ans told(VMsg&q,int fd=-1){ if(!v.ask(q,fd))return {-1}; return {q.status,q.ready,q.inflight,(u32)q.w,(u32)q.h,q.err,q.pts}; }
  Ans ask(int op,const void*data=nullptr,size_t n=0,u64 pts=0,u64 flags=0){ VMsg q; memset(&q,0,sizeof q); q.op=(u32)op; q.color=port[1].color; q.pts=(i64)pts; q.flags=(u32)flags; q.size=n; q.w=(int)port[0].w; q.h=(int)port[0].h; if(op==V_OPEN){ Ans a{}; a.status=v.open_(k->codec|(k->enc?2:0),k->enc?8<<20:2<<20)?0:-1; return a; } if(n&&!v.data(data,n))return {-1}; Ans a=told(q); if(op==V_CLOSE)v.shut(); return a; }
  Ans picture(BufferHandle*b,bool eos,bool idle){ VMsg q; memset(&q,0,sizeof q); q.op=V_OUT; q.color=port[1].color; q.eos=eos; q.wait=idle; q.w=b->width; q.h=b->height; q.stride=b->stride; q.uv=(u64)b->stride*((b->height+1)&~1); q.size=(u64)b->size; return told(q,b->fd); }
  void event(u32 e,u32 a,u32 b){ if(cb.event)cb.event(this,app,e,a,b,nullptr); }
  void done(int p,Hdr*h){ if(p)cb.filled(this,app,h); else cb.emptied(this,app,h); }
  void giveback(int p){ for(;;){ pthread_mutex_lock(&m); auto&q=p?out:in; Hdr*h=q.empty()?nullptr:q.get(); pthread_mutex_unlock(&m); if(!h)return; if(p){ h->filled=0; h->flags=0; } done(p,h); } }
  void wait(){ pthread_cond_wait(&cv,&m); }
  bool full(int p){ return !port[p].enabled||have[p]>=port[p].count; }
  void flush_host(){ Ans a=ask(V_FLUSH); (void)a; ready=inflight=0; eos_in=eos_out=false;
    while(!times.empty())times.get(); unit=0;
  }
  void command(Cmd c){ switch(c.c){
    case cState: { int s=(int)c.p; if(s==Idle&&st==Loaded){ pthread_mutex_lock(&m); while(!stop&&!(full(0)&&full(1)))wait(); pthread_mutex_unlock(&m); } else if(s==Idle){ flush_host(); giveback(0); giveback(1); } else if(s==Loaded){ pthread_mutex_lock(&m); while(!stop&&(have[0]||have[1]))wait(); pthread_mutex_unlock(&m); } pthread_mutex_lock(&m); st=s; pthread_mutex_unlock(&m); event(evDone,cState,c.p); break; }
    case cFlush: { flush_host(); for(u32 p=0;p<2;p++)if(c.p==p||c.p==~0u)giveback((int)p); for(u32 p=0;p<2;p++)if(c.p==p||c.p==~0u)event(evDone,cFlush,p); if(c.p==~0u)event(evDone,cFlush,~0u); break; }
    case cDisable: for(u32 p=0;p<2;p++)if(c.p==p||c.p==~0u){ port[p].enabled=0; giveback((int)p); pthread_mutex_lock(&m); while(!stop&&have[p])wait(); pthread_mutex_unlock(&m); event(evDone,cDisable,p); } break;
    case cEnable: for(u32 p=0;p<2;p++)if(c.p==p||c.p==~0u){ port[p].enabled=1; pthread_mutex_lock(&m); while(!stop&&st!=Loaded&&!full((int)p))wait(); pthread_mutex_unlock(&m); if(p)changing=false; event(evDone,cEnable,p); } break; } }
  void shape(const Ans&a){ if(!a.w||!a.h)return; crop[0]=a.w; crop[1]=a.h; if((a.w!=port[1].w||a.h!=port[1].h)&&!changing){ LOG(4,"size %{public}ux%{public}u -> %{public}ux%{public}u",port[1].w,port[1].h,a.w,a.h); set_size(1,a.w,a.h); changing=true; event(evPort,1,0); } }
  void set_size(int p,u32 w,u32 h){ PortDef&d=port[p]; d.w=w; d.h=h; if((p!=0)!=k->enc){ d.stride=(int)w; d.slice=h; d.bufsize=w*h*3/2; } else { u32 z=w*h*3/4; if(z<(1u<<20))z=1u<<20; z=(z+4095)&~4095u; if(d.bufsize<z)d.bufsize=z; } }
  void work(){ prctl_name(); pthread_mutex_lock(&m); while(!stop){
      if(!cmds.empty()){ Cmd c=cmds.get(); pthread_mutex_unlock(&m); command(c); pthread_mutex_lock(&m); continue; }
      bool run=st==Executing&&!broken;
      if(k->enc){ if(!run||!film())wait(); continue; }
      if(run&&!out.empty()&&!changing&&port[1].enabled&&!eos_out&&(ready>0||inflight>0||eos_in)){ Hdr*h=out.v[out.t%64]; pthread_mutex_unlock(&m); auto*bh=(BufferHandle*)h->buf;
        Ans a={-1}; if(bh&&bh->fd>=0)a=picture(bh,eos_in,in.empty()); if(a.status<0){ LOG(6,"no picture: %{public}d",a.pad); pthread_mutex_lock(&m); broken=true; pthread_mutex_unlock(&m); event(evError,NoRes,0); pthread_mutex_lock(&m); continue; } if(!a.status)shape(a); pthread_mutex_lock(&m);
         ready=a.ready; inflight=a.inflight; if(a.status==1||a.status==2){ out.get(); pthread_mutex_unlock(&m); h->off=0; h->ts=a.pts; h->flags=0; h->filled=a.status==1?(u32)bh->size:0; if(a.status==2){ h->flags=fEOS; eos_out=true; LOG(4,"end of stream: %{public}u in, %{public}u out",(u32)nin,(u32)nout); } else if(!nout++)LOG(4,"first picture"); done(1,h); pthread_mutex_lock(&m); continue; } }
      if(run&&!in.empty()&&!eos_in&&ready+inflight<12){ Hdr*h=in.v[in.t%64]; pthread_mutex_unlock(&m); Ans a{}; if(h->filled){ a=ask(V_IN,h->buf+h->off,h->filled,(u64)h->ts,h->flags); } pthread_mutex_lock(&m); if(a.status==3){ ready=a.ready; inflight=a.inflight; nap(); continue; } in.get(); pthread_mutex_unlock(&m); nin++; bool e=h->flags&fEOS; h->filled=0; pthread_mutex_lock(&m); if(a.w||a.inflight){ ready=a.ready; inflight=a.inflight; } if(e)eos_in=true; pthread_mutex_unlock(&m); done(0,h); if(a.status<0){ LOG(6,"decoding failed: %{public}d",a.pad); event(evError,NoRes,0); broken=true; } shape(a); pthread_mutex_lock(&m); continue; }
      if(run&&(inflight>0||eos_in)&&!eos_out&&!out.empty())nap(); else wait(); } pthread_mutex_unlock(&m); ask(V_CLOSE); }
  void nap(){ timespec t; clock_gettime(CLOCK_MONOTONIC,&t); t.tv_nsec+=1000000; if(t.tv_nsec>=1000000000){ t.tv_sec++; t.tv_nsec-=1000000000; } pthread_cond_timedwait(&cv,&m,&t); }
  static void prctl_name(){ pthread_setname_np(pthread_self(),"msh-video"); }
  void wake(){ pthread_cond_broadcast(&cv); }
};
static bool ours(Comp*c){ return c&&c->k; }
static u32 c_version(Comp*c,char*n,u32*a,u32*b,void*){ strcpy(n,c->k->name); *a=*b=0x00000101; return OK; }
static u32 c_command(Comp*c,u32 cmd,u32 p,void*){ if(!ours(c)||cmd>cEnable)return BadParam; pthread_mutex_lock(&c->m); bool ok=c->cmds.put({cmd,p}); c->wake(); pthread_mutex_unlock(&c->m); return ok?OK:NoRes; }
// what an encoder is told and asked besides, kept as it came; 0: not one of these
static u32 e_get(Comp*c,u32 i,u32*u){ if(!c->k->enc)return 0; if(i==0x6fa00001){ u[3]=u[2]?2:8; return 1; } if(i==0x06000004){ u[3]=c->control; u[4]=c->bitrate; return 1; }
  if(i==0x0600000d||i==0x6fa00007){ u32 n=u[0]/4; if(n>64||n<5)return 0; /* a profile must be there before the first time it is set: without one HarmonyOS leaves out how often a key picture is wanted, and every picture became one */
    if(i==0x0600000d&&n>15){ u[14]=8; u[15]=0x800; } else if(i==0x6fa00007)u[3]=1;
    for(u32 k=0;k<c->nkept;k++)if(c->kept[k][0]==u[0]&&c->kept[k][63]==i)memcpy(u+2,c->kept[k]+2,(n-2)*4); return 1; } return 0; }
static u32 e_set(Comp*c,u32 i,const u32*u){ if(!c->k->enc)return 0; switch(i){
  case 0x6fa00002: LOG(4,"encoder port %{public}u uses buffer type %{public}u",u[2],u[3]); return (u[2]?u[3]==2:u[3]==8||u[3]==4)?1:BadParam;
  case 0x6fa00004: { u32 f=u[3]?u[3]:u[4]; LOG(4,"encoder port %{public}u: %{public}u %{public}u",u[2],u[3],u[4]); if(!u[2]){ if(f!=24&&f!=25&&f!=35&&f!=36)return BadParam; c->port[0].color=f; } return 1; }
  case 0x06000004: c->control=u[3]==2?2:1; if(u[4])c->bitrate=u[4]; LOG(4,"%{public}u bits per second",c->bitrate); return 1;
  case 0x06000011: if(u[3]){ c->bitrate=u[3]; c->set=false; } return 1; case 0x06000012: if(u[3])c->port[0].rate=u[3]; return 1; case 0x06000013: c->key=true; return 1;
  // An even quality instead of a number of bits (the cut-out of the person in a film with cinema effects), and the range of the quantizer it may use, u[3] to u[2]. MediaCodec's encoders seldom have such a mode: it gets as many bits as pictures of that quality take,
  // 0.08 for each pixel at 28 and twice as many for every 6 less
  case 0x6fa00005: c->even=true; LOG(4,"an even quality, %{public}u",u[3]); return 1;
  case 0x6fa0000e: { u32 q=u[2]>u[3]?u[3]:u[2]; if(c->even&&q<=51){ float b=0.08f*(float)c->port[0].w*(float)c->port[0].h*(float)(c->port[0].rate>>16?c->port[0].rate>>16:30); for(;q<28;q++)b*=1.1225f; for(;q>28;q--)b/=1.1225f; c->bitrate=b<100e3f?100000:b>80e6f?80000000:(u32)b; } LOG(4,"quantizer %{public}u to %{public}u: %{public}u bits per second",u[3],u[2],c->bitrate); return 1; }
  case 0x0600000d: case 0x6fa00007: { u32 n=u[0]/4; if(n>62||n<5)return 0; u32 k=0; while(k<c->nkept&&c->kept[k][63]!=i)k++; if(k==8)return 0; if(k==c->nkept)c->nkept++; memcpy(c->kept[k],u,n*4); c->kept[k][63]=i; u32 g=i==0x0600000d?u[4]+1:u[5]; c->gop=g?g:1; LOG(4,"a key picture every %{public}u, profile %{public}x",c->gop,i==0x0600000d?(u[0]>=64?u[14]:0):u[3]); return 1; } } return 0; }
static u32 c_get(Comp*c,u32 i,void*v){ u32*u=(u32*)v; if(!ours(c)||!v)return BadParam;
  if(u32 e=e_get(c,i,u))return e==1?OK:e;
  switch(i){
  case 0x02000001: { u32 p=u[2]; if(p>1||u[0]<sizeof(PortDef))return BadParam; memcpy(v,&c->port[p],sizeof(PortDef)); return OK; }
  case 0x6fa00001: u[3]=u[2]==0?2:4; return OK;                             // input: shared memory, output: screen buffers
  case 0x6fa00003: *(u64*)(u+4)=0; return OK;
  case 0x0700000f: u[3]=u[4]=0; u[5]=c->crop[0]?c->crop[0]:c->port[1].w; u[6]=c->crop[1]?c->crop[1]:c->port[1].h; return OK; }
  LOG(4,"get %{public}x size %{public}u: not supported",i,u[0]); return BadIndex; }
static u32 c_set(Comp*c,u32 i,const void*v){ auto*u=(const u32*)v; if(!ours(c)||!v)return BadParam;
  if(u32 e=e_set(c,i,u))return e==1?OK:e;
  switch(i){
  case 0x02000001: { auto*d=(const PortDef*)v; if(d->port>1||d->size<sizeof(PortDef))return BadParam; PortDef&o=c->port[d->port]; if(d->bufsize&&d->port==0)o.bufsize=d->bufsize>64u<<20?64u<<20:d->bufsize; if(d->count>=o.mincount&&d->count<=32)o.count=d->count; o.rate=d->rate; if(d->w&&d->h&&d->w<=16384&&d->h<=16384){ c->set_size((int)d->port,d->w,d->h); if(!d->port)c->set_size(1,d->w,d->h); } LOG(4,"port %{public}u: %{public}ux%{public}u, %{public}u x %{public}u bytes, format %{public}u",d->port,o.w,o.h,o.count,o.bufsize,o.color); return OK; }
  case 0x6fa00002: LOG(4,"port %{public}u uses buffer type %{public}u",u[2],u[3]); return u[3]==(u[2]?4u:2u)?OK:BadParam;
  case 0x6fa00004: { u32 f=u[3]?u[3]:u[4]; LOG(4,"port %{public}u: %{public}u %{public}u",u[2],u[3],u[4]); if(u[2]==1){ if((f!=12||PHONE)&&f!=24&&f!=25&&f!=35&&f!=36)return BadParam; c->port[1].color=f; } return OK; }
  case 0x6fa0000a: return OK;
  case 0x6fa00028: if(!c->k->enc)break; LOG(4,"B pictures wished (%{public}u): made without",u[2]); return OK; // HarmonyOS asks for B pictures when the model's list says its encoder has them, and gives the film up when it hears no. A stream without them is right for every player
  case 0x6fa00010: return OK; }                                            // low latency: the stream itself says how many pictures have to wait, nothing else is held back
  LOG(4,"set %{public}x size %{public}u: not supported",i,u[0]); if(c->k->enc){ u32 n=u[0]/4; if(n>10)n=10; char t[128]; int o=0; for(u32 j=2;j<n;j++)o+=snprintf(t+o,sizeof t-(size_t)o,"%x ",u[j]); if(o)LOG(4,"  %{public}s",t); } return BadIndex; }
static u32 c_ext(Comp*,const char*n,u32*){ LOG(4,"extension %{public}s",n); return BadIndex; }
static u32 c_state(Comp*c,u32*s){ *s=(u32)c->st; return OK; }
static u32 c_buf(Comp*c,Hdr**o,u32 p,void*app,u32 n,u8*b){ if(!ours(c)||p>1||!o)return BadParam; auto*h=(Hdr*)calloc(1,sizeof(Hdr)); h->size=sizeof(Hdr); h->ver=c->ver; h->buf=b; h->alloc=n; h->app=app; h->inport=0; h->outport=1; *o=h; pthread_mutex_lock(&c->m); c->have[p]++; c->port[p].populated=c->have[p]>=c->port[p].count; c->wake(); pthread_mutex_unlock(&c->m); return OK; }
static u32 c_alloc(Comp*c,Hdr**o,u32 p,void*app,u32 n){ if((p&&!c->k->enc)||n>64u<<20)return BadParam; u8*b=(u8*)calloc(1,n); u32 r=b?c_buf(c,o,p,app,n,b):(u32)NoRes; if(r)free(b); else (*o)->plat=b; return r; }
static u32 c_free(Comp*c,u32 p,Hdr*h){ if(!ours(c)||p>1||!h)return BadParam; free(h->plat); free(h); pthread_mutex_lock(&c->m); if(c->have[p])c->have[p]--; c->port[p].populated=0; c->wake(); pthread_mutex_unlock(&c->m); return OK; }
static u32 c_queue(Comp*c,Hdr*h,int p){ if(!ours(c)||!h)return BadParam; if(!p&&(h->off>h->alloc||h->filled>h->alloc-h->off))return BadParam; pthread_mutex_lock(&c->m); bool ok=(p?c->out:c->in).put(h); c->wake(); pthread_mutex_unlock(&c->m); return ok?OK:NoRes; }
static u32 c_empty(Comp*c,Hdr*h){ return c_queue(c,h,0); } static u32 c_fill(Comp*c,Hdr*h){ return c_queue(c,h,1); }
static u32 c_calls(Comp*c,Calls*k,void*app){ c->cb=*k; c->app=app; return OK; }
static u32 c_deinit(Comp*){ return OK; } static u32 c_none(Comp*,u32,void*,u32,void*){ return NotImpl; } static u32 c_egl(Comp*,Hdr**,u32,void*,void*){ return NotImpl; }
static u32 c_role(Comp*c,u8*r,u32 i){ if(i)return NoMore; strcpy((char*)r,c->k->role); return OK; }
EXPORT u32 OMX_Init(){ return OK; } EXPORT u32 OMX_Deinit(){ return OK; }
EXPORT u32 OMX_ComponentNameEnum(char*n,u32 len,u32 i){ if(i>=sizeof kinds/sizeof*kinds)return NoMore; if(strlen(kinds[i].name)>=len)return BadParam; strcpy(n,kinds[i].name); return OK; }
EXPORT u32 OMX_GetRolesOfComponent(const char*n,u32*num,u8**roles){ for(auto&k:kinds)if(!strcmp(n,k.name)){ if(roles&&*num)strcpy((char*)roles[0],k.role); *num=1; return OK; } *num=0; return BadName; }
EXPORT u32 OMX_GetComponentsOfRole(const char*r,u32*num,u8**names){ for(auto&k:kinds)if(!strcmp(r,k.role)){ if(names&&*num)strcpy((char*)names[0],k.name); *num=1; return OK; } *num=0; return OK; }
EXPORT u32 OMX_SetupTunnel(void*,u32,void*,u32){ return NotImpl; } EXPORT u32 OMX_GetContentPipe(void**,const char*){ return NotImpl; }
EXPORT u32 OMX_GetHandle(void**out,char*name,void*app,Calls*cb){ const Kind*k=nullptr; for(auto&x:kinds)if(!strcmp(name,x.name))k=&x; if(!k){ LOG(4,"no %{public}s",name); return BadName; } 
  auto*c=new Comp; memset((void*)(Table*)c,0,sizeof(Table)); c->k=k; c->size=sizeof(Table); c->ver=0x00000101; c->app=app; c->cb=*cb; c->version=c_version; c->Table::command=c_command; c->getp=c->getc=c_get; c->setp=c->setc=c_set; c->ext=c_ext; c->state=c_state; c->tunnel=c_none; c->use=c_buf; c->alloc=c_alloc; c->free_=c_free; c->empty=c_empty; c->fill=c_fill; c->calls=c_calls; c->deinit=c_deinit; c->egl=c_egl; c->role=c_role;
  pthread_condattr_t ca; pthread_condattr_init(&ca); pthread_condattr_setclock(&ca,CLOCK_MONOTONIC); pthread_cond_init(&c->cv,&ca); c->id=__atomic_fetch_add(&next_id,1,__ATOMIC_RELAXED); for(int p=0;p<2;p++){ PortDef&d=c->port[p]; memset((void*)&d,0,sizeof d); d.size=sizeof d; d.ver=c->ver; d.port=p; d.dir=p; d.count=p?8:6; d.mincount=p?4:2; d.enabled=1; d.domain=1; d.coding=(p!=0)==k->enc?k->coding:0; d.color=(p!=0)==k->enc?0:24; c->set_size(p,1920,1080); }
  Ans a=c->ask(V_OPEN); if(a.status<0){ LOG(6,"the other side refused a decoder"); delete c; return NoRes; } if(pthread_create(&c->th,0,[](void*p)->void*{ ((Comp*)p)->work(); return nullptr; },c)){ delete c; return NoRes; } *out=(Table*)c; LOG(4,"%{public}s opened",name); return OK; }
EXPORT u32 OMX_FreeHandle(void*h){ auto*c=(Comp*)(Table*)h; if(!ours(c))return BadParam; pthread_mutex_lock(&c->m); c->stop=true; c->wake(); pthread_mutex_unlock(&c->m); pthread_join(c->th,0); c->k=nullptr; delete c; return OK; }
