// The Android side of the display: gives HarmonyOS memory that Android's compositor can show, and hands the finished pictures to it (SurfaceControl), so nothing
// is copied between render_service and the screen. Built without the NDK: the few functions of the public libraries are declared here.
#include "disp.h"
#include "rotation.h"
#include "vib.h"
#include "sen.h"
// 本文件 -nostdinc 不引入 socket 头，按 Linux/aarch64 UAPI 提供回退定义（与原有 0x4000 / 0x4040 一致）
#ifndef MSG_NOSIGNAL
#define MSG_NOSIGNAL 0x4000
#endif
#ifndef MSG_DONTWAIT
#define MSG_DONTWAIT 0x40
#endif
#ifndef SHUT_RDWR
#define SHUT_RDWR 2
#endif
#define J extern "C" __attribute__((visibility("default")))
extern "C" {
void*dlopen(const char*,int); void*dlsym(void*,const char*);
typedef __SIZE_TYPE__ size_t; typedef long ssize_t; struct iovec{ void*b; size_t n; }; struct msghdr{ void*name; u32 namelen; iovec*iov; size_t iovlen; void*control; size_t controllen; int flags; }; struct pollfd{ int fd; short ev,rev; };
int socket(int,int,int); int bind(int,const void*,u32); int listen(int,int); int accept4(int,void*,u32*,int); int shutdown(int,int); ssize_t sendmsg(int,const msghdr*,int); ssize_t recvmsg(int,msghdr*,int); int poll(pollfd*,unsigned long,int); int close(int); int dup(int); int fstat(int,void*); int getsockopt(int,int,int,void*,u32*); u32 getuid(); int usleep(u32); int fcntl(int,int,...); ssize_t readlink(const char*,char*,size_t); int access(const char*,int); int open(const char*,int,...); int snprintf(char*,size_t,const char*,...); int memcmp(const void*,const void*,size_t); long lseek(int,long,int); int memfd_create(const char*,unsigned); int ftruncate(int,long); void*mmap(void*,size_t,int,int,int,long); int munmap(void*,size_t); long syscall(long,...); struct timespec{ long s,n; }; int clock_gettime(int,timespec*);
  int eventfd(u32,int);
  ssize_t read(int,void*,size_t);
  ssize_t write(int,const void*,size_t);

void*memset(void*,int,size_t); void*memcpy(void*,const void*,size_t); size_t strlen(const char*); int*__errno(); int pthread_create(long*,const void*,void*(*)(void*),void*); int pthread_detach(long); int __android_log_print(int,const char*,const char*,...);
struct AHB; struct AHBDesc{ u32 w,h,layers,format; u64 usage; u32 stride,r0; u64 r1; }; struct NH{ int version,numFds,numInts,data[]; };
int AHardwareBuffer_allocate(const AHBDesc*,AHB**); void AHardwareBuffer_describe(const AHB*,AHBDesc*); void AHardwareBuffer_release(AHB*); const NH*AHardwareBuffer_getNativeHandle(const AHB*);
struct Win; struct SC; struct Tx; struct Stats; Win*ANativeWindow_fromSurface(void*env,void*surface); void ANativeWindow_release(Win*);
SC*ASurfaceControl_createFromWindow(Win*,const char*); SC*ASurfaceControl_create(SC*,const char*); void ASurfaceControl_acquire(SC*); void ASurfaceControl_release(SC*); Tx*ASurfaceTransaction_create(); void ASurfaceTransaction_delete(Tx*); void ASurfaceTransaction_apply(Tx*);
void ASurfaceTransaction_setBuffer(Tx*,SC*,AHB*,int fence); void ASurfaceTransaction_setVisibility(Tx*,SC*,signed char); void ASurfaceTransaction_setDesiredPresentTime(Tx*,long); void ASurfaceTransaction_setZOrder(Tx*,SC*,int); void ASurfaceTransaction_setGeometry(Tx*,SC*,const ARect&src,const ARect&dst,int tr); void ASurfaceTransaction_setBufferAlpha(Tx*,SC*,float); void ASurfaceTransaction_setBufferTransparency(Tx*,SC*,signed char); void ASurfaceTransaction_setColor(Tx*,SC*,float,float,float,float,int); void ASurfaceTransaction_setOnComplete(Tx*,void*,void(*)(void*,Stats*)); void ASurfaceTransaction_setFrameRate(Tx*,SC*,float,signed char); void ASurfaceTransaction_reparent(Tx*,SC*,SC*);
void ASurfaceTransaction_setCrop(Tx*,SC*,const ARect&);
int AHardwareBuffer_lock(AHB*,u64 usage,int fence,const ARect*,void**); int AHardwareBuffer_unlock(AHB*,int*fence);
int ASurfaceTransactionStats_getPreviousReleaseFenceFd(Stats*,SC*); struct AA; struct AAB; int AAudio_createStreamBuilder(AAB**); void AAudioStreamBuilder_setFormat(AAB*,int); void AAudioStreamBuilder_setSampleRate(AAB*,int); void AAudioStreamBuilder_setChannelCount(AAB*,int); void AAudioStreamBuilder_setDirection(AAB*,int); void AAudioStreamBuilder_setInputPreset(AAB*,int); void AAudioStreamBuilder_setDataCallback(AAB*,int(*)(AA*,void*,void*,int),void*); void AAudioStreamBuilder_setErrorCallback(AAB*,void(*)(AA*,void*,int),void*); int AAudioStreamBuilder_openStream(AAB*,AA**); int AAudioStreamBuilder_delete(AAB*); void AAudioStreamBuilder_setPerformanceMode(AAB*,int);
int AAudioStream_requestStart(AA*); int AAudioStream_close(AA*); int AAudioStream_getBufferSizeInFrames(AA*); int AAudioStream_setBufferSizeInFrames(AA*,int); int AAudioStream_getFramesPerBurst(AA*); int AAudioStream_getXRunCount(AA*); int AAudioStream_getPerformanceMode(AA*); long AAudioStream_getFramesWritten(AA*); int AAudioStream_getTimestamp(AA*,int,long*,long*); const char*AAudio_convertResultToText(int); int AAudioStream_getChannelCount(AA*); int AAudioStream_getSampleRate(AA*); int AAudioStream_getFormat(AA*);
void*AChoreographer_getInstance(); void AChoreographer_postFrameCallback64(void*,void(*)(u64,void*),void*); void*ALooper_prepare(int); int ALooper_pollOnce(int,int*,int*,void**); void ALooper_wake(void*); }
#define LOG(...) __android_log_print(4,"msh",__VA_ARGS__)
// 3 态轻量 futex 互斥锁（0=未锁, 1=已锁无等待者, 2=有等待者）：替代原 usleep(20) 消除 Linux timer slack 带来的百微秒级锁抖动
struct Lk{
  u32 v=0;
  void lock(){
    u32 z=0;
    if(__atomic_compare_exchange_n(&v,&z,1,false,__ATOMIC_ACQUIRE,__ATOMIC_RELAXED))return;
    for(int i=0;i<160;i++){
      z=0;
      if(__atomic_compare_exchange_n(&v,&z,1,false,__ATOMIC_ACQUIRE,__ATOMIC_RELAXED))return;
      asm volatile("yield");
    }
    while(__atomic_exchange_n(&v,2,__ATOMIC_ACQUIRE)!=0)syscall(98,&v,0x80,2,nullptr,nullptr,0);
  }
  void unlock(){
    if(__atomic_exchange_n(&v,0,__ATOMIC_RELEASE)==2)syscall(98,&v,0x81,1,nullptr,nullptr,0);
  }
};
struct Buf{ u64 ino; AHB*b; u32 w,h; int pins; bool dead; Buf*next; }; static Buf*bufs[256]; static Lk bl; static u32 nbuf;
static Buf*buf_get(u64 ino,int pin){ bl.lock(); Buf*b=bufs[ino&255]; while(b&&b->ino!=ino)b=b->next; if(b)b->pins+=pin; bl.unlock(); return b; }
static void buf_drop(u64 ino,int pin,bool dead){ bl.lock(); for(Buf**p=&bufs[ino&255];*p;p=&(*p)->next)if((*p)->ino==ino){ Buf*b=*p; b->pins-=pin; b->dead|=dead; if(b->dead&&b->pins<=0){ *p=b->next; nbuf--; bl.unlock(); AHardwareBuffer_release(b->b); delete b; return; } break; } bl.unlock(); }
void*operator new(size_t n){ extern void*malloc_(size_t)__asm__("malloc"); void*p=malloc_(n); memset(p,0,n); return p; } void operator delete(void*p)noexcept{ extern void free_(void*)__asm__("free"); free_(p); } void operator delete(void*p,size_t)noexcept{ operator delete(p); }
static bool put(int s,const DMsg&m,size_t n,int fd,int how=0x4000){ iovec v={(void*)&m,n}; struct{ u64 len; int level,type; int fd,pad; }c={20,1,1,fd,0}; msghdr h; memset(&h,0,sizeof h); h.iov=&v; h.iovlen=1; if(fd>=0){ h.control=&c; h.controllen=sizeof c; } return sendmsg(s,&h,how)==(ssize_t)n; }
static int get(int s,DMsg&m,int*fds,int cap){ iovec v={&m,sizeof m}; alignas(8) u8 c[128]; msghdr h; memset(&h,0,sizeof h); h.iov=&v; h.iovlen=1; h.control=c; h.controllen=sizeof c; ssize_t r=recvmsg(s,&h,0x40000000); if(r<(ssize_t)D_HEAD)return -1; int n=0; if(h.controllen>=16){ u64 len; memcpy(&len,c,8); int k=(int)(len-16)/4; for(int i=0;i<k;i++){ int f; memcpy(&f,c+16+4*i,4); if(n<cap)fds[n++]=f; else close(f); } } return n; }
// ---- the screen ----
static SC*root,*sc[D_MAXL]; static Win*cur_win; static u64 onsc[D_MAXL]; static bool shown[D_MAXL]; static Lk sl; static int W,H,HZ=120,DPI=400; static int comp=-1; static u64 last_done,frames,pulse; /* pulse: when the last picture came and which it was, in one number (Rate.kt) */ static bool visible; static Lk cl;
static int off;
// 性能档位（0=均衡, 1=性能, 2=省电）、刷新率上限（0=自动）、热节流等级（0=正常, 1=偏热, 2=过热）与稳帧防闪开关（0=默认LTPO, 1=禁止静止归零）
static int perf_mode=0,cap_hz=0,thermal_lvl=0,steady_mode=0;
// 按需 VSync 与 LTPO 静态降刷状态：无动画时停止 120 Hz Choreographer 空转并释放高刷投票
static u32 vsync_wanted=1,vsync_tail=0,ltpo_active=0;
static u64 last_show_ns=0;
static int pace;
static int eff_hz(){
  if(pace&&pace<60)return pace;
  int target=pace?pace:HZ;
  int cap=__atomic_load_n(&cap_hz,__ATOMIC_RELAXED);
  int mode=__atomic_load_n(&perf_mode,__ATOMIC_RELAXED);
  int therm=__atomic_load_n(&thermal_lvl,__ATOMIC_RELAXED);
  if(cap>=30&&cap<target)target=cap;
  if(mode==2&&cap==0&&target>60)target=60;
  if(mode!=1){
    if(therm>=2&&target>60)target=60;
    else if(therm==1&&target>90)target=90;
  }
  return target<30?30:target;
}
static void tell(u32 type,u64 seq){ cl.lock(); if(comp>=0){ DMsg m; memset(&m,0,D_HEAD); m.type=type; m.seq=seq; put(comp,m,D_HEAD,-1,type==D_VSYNC?0x4040:0x4000); } cl.unlock(); } // a beat that finds no room is dropped, nothing may wait behind it
// What the panel shows (its layers with their buffers) can be held, to make a small picture of it: when HarmonyOS' screen is left, sent to sleep or switched off. Nothing of it runs for each picture but the copy of the list.
// Android 14 on: a picture whose white is brighter than an ordinary white
static void(*bright)(Tx*,SC*,float,float); static void(*space)(Tx*,SC*,int); static float over[D_MAXL];
// Android 12+ (API 31) 高刷策略接口：活跃帧请求目标刷率，静态闲置期投 0 Hz 放行 LTPO 硬件自动降刷省电
static void(*rate_strategy)(Tx*,SC*,float,signed char,signed char);
static void set_sc_rate(Tx*t,SC*s,float hz,bool force=true){
  static bool looked;
  if(!looked){ looked=true; if(void*l=dlopen("libandroid.so",2))rate_strategy=(decltype(rate_strategy))dlsym(l,"ASurfaceTransaction_setFrameRateWithChangeStrategy"); }
  if(rate_strategy)rate_strategy(t,s,hz,0,force&&hz>0.f?1:0); else ASurfaceTransaction_setFrameRate(t,s,hz,0);
}
// Android 12+ ADPF (APerformanceHintManager)：将送显线程与同 UID 鸿蒙渲染核心线程（render_service / RSUniRenderThread / composer）
// 纳入系统性能提示会话，结合性能档位与热状态动态调节目标时长，既防掉帧又杜绝无效满血拉频发热。
static struct Adpf {
  bool inited,ok;
  void*mgr,*session;
  void*(*get_mgr)();
  void*(*create_s)(void*,const int*,size_t,long);
  int(*set_threads)(void*,const int*,size_t);
  int(*update_target)(void*,long);
  int(*report_actual)(void*,long);
  void(*close_s)(void*);
  int tids[16]; int ntids; int serve_tid;
  long target_ns; u64 last_frame_ns,ema_work_ns;
  Lk l;
} adpf;
static void adpf_init(){
  if(adpf.inited)return;
  adpf.inited=true;
  void*l=dlopen("libandroid.so",2); if(!l)return;
  adpf.get_mgr=(decltype(adpf.get_mgr))dlsym(l,"APerformanceHint_getManager");
  adpf.create_s=(decltype(adpf.create_s))dlsym(l,"APerformanceHint_createSession");
  adpf.set_threads=(decltype(adpf.set_threads))dlsym(l,"APerformanceHint_setThreads");
  adpf.update_target=(decltype(adpf.update_target))dlsym(l,"APerformanceHint_updateTargetWorkDuration");
  adpf.report_actual=(decltype(adpf.report_actual))dlsym(l,"APerformanceHint_reportActualWorkDuration");
  adpf.close_s=(decltype(adpf.close_s))dlsym(l,"APerformanceHint_closeSession");
  if(adpf.get_mgr&&adpf.create_s&&adpf.report_actual){
    adpf.mgr=adpf.get_mgr();
    adpf.ok=adpf.mgr!=nullptr;
  }
}
static void adpf_close_locked(){
  if(adpf.session&&adpf.close_s)adpf.close_s(adpf.session);
  adpf.session=nullptr; adpf.target_ns=0; adpf.ema_work_ns=0;
}
static void adpf_sync_threads_locked(long target){
  if(!adpf.ok)return;
  int list[17]; int n=0;
  if(adpf.serve_tid>0)list[n++]=adpf.serve_tid;
  for(int i=0;i<adpf.ntids&&n<17;i++)if(adpf.tids[i]>0&&adpf.tids[i]!=adpf.serve_tid)list[n++]=adpf.tids[i];
  if(!n)return;
  if(!adpf.session){
    adpf.session=adpf.create_s(adpf.mgr,list,(size_t)n,target);
    if(adpf.session){ adpf.target_ns=target; LOG("ADPF hint session active (%d threads, target %ld us)",n,target/1000); }
    else if(n>1&&adpf.serve_tid>0){
      // 若个别机型（如部分 ColorOS 版本）限制跨子进程 tid，则自动回退到本进程 serve_tid 并记录告警
      adpf.session=adpf.create_s(adpf.mgr,&adpf.serve_tid,1,target);
      if(adpf.session){ adpf.target_ns=target; LOG("ADPF cross-process tids rejected (%d); fallback to host thread (target %ld us)",n,target/1000); }
    }
  } else if(adpf.set_threads){
    if(adpf.set_threads(adpf.session,list,(size_t)n)!=0&&adpf.serve_tid>0){
      static bool warned_fb;
      if(!warned_fb){ warned_fb=true; LOG("ADPF setThreads rejected cross-process tids; keeping host thread"); }
      adpf.set_threads(adpf.session,&adpf.serve_tid,1);
    }
  }
}
static void adpf_report(u64 work_ns,u64 period_ns){
  int mode=__atomic_load_n(&perf_mode,__ATOMIC_RELAXED);
  int therm=__atomic_load_n(&thermal_lvl,__ATOMIC_RELAXED);
  adpf.l.lock();
  if(mode==2||__atomic_load_n(&off,__ATOMIC_ACQUIRE)||!__atomic_load_n(&visible,__ATOMIC_ACQUIRE)){
    adpf_close_locked();
    adpf.l.unlock();
    return;
  }
  if(!adpf.inited)adpf_init();
  if(adpf.ok){
    u64 pct=mode==1?82ull:94ull;
    long target=(long)(period_ns*pct/100ull);
    if(therm>=2&&mode!=1)target=(long)((u64)target*135ull/100ull);
    else if(therm==1&&mode!=1)target=(long)((u64)target*116ull/100ull);
    if(target<4500000)target=4500000;
    if(target>22000000)target=22000000;
    if(!adpf.session){
      adpf.serve_tid=(int)syscall(178);
      adpf_sync_threads_locked(target);
    } else if(adpf.update_target&&(target>adpf.target_ns+400000||target+400000<adpf.target_ns)){
      adpf.update_target(adpf.session,target);
      adpf.target_ns=target;
    }
    if(adpf.session){
      adpf.ema_work_ns=adpf.ema_work_ns?(adpf.ema_work_ns*3+work_ns*2)/5:work_ns;
      long actual=(long)adpf.ema_work_ns;
      if(actual<1000000)actual=1000000;
      if(actual>35000000)actual=35000000;
      adpf.report_actual(adpf.session,actual);
    }
  }
  adpf.l.unlock();
}
static void light(Tx*t,SC*s,u32 i,float o){ if(o<1)o=1; if(o==over[i])return; static bool looked; if(!looked){ looked=true; if(void*l=dlopen("libandroid.so",2)){ bright=(decltype(bright))dlsym(l,"ASurfaceTransaction_setExtendedRangeBrightness"); space=(decltype(space))dlsym(l,"ASurfaceTransaction_setBufferDataSpace"); } LOG("brighter than white: %s",bright&&space?"possible":"not with this Android"); }
  if(!bright||!space)return; if((o>1)!=(over[i]>1)){ static int said; if(said++<20)LOG("layer %u: HDR %s",i,o>1?"on":"off"); } over[i]=o; space(t,s,o>1?0x18810000:0); bright(t,s,o,o); } // 0x18810000: sRGB that may go beyond its white
struct Held{ u32 n; int w,h; DLayer l[D_MAXL]; }; static DLayer now_l[D_MAXL]; static u32 now_n; static Held*slept;
static Held*hold(){ sl.lock(); Held*q=nullptr; if(now_n){ q=new Held; q->w=W; q->h=H; for(u32 i=0;i<now_n;i++){ DLayer&d=now_l[i]; if(!(d.flags&1)&&!buf_get(d.ino,1))continue; q->l[q->n++]=d; } } sl.unlock(); return q; }
static void let_go(Held*q){ if(!q)return; for(u32 i=0;i<q->n;i++)if(!(q->l[i].flags&1))buf_drop(q->l[i].ino,1,false); delete q; }
static void paint(Held*q,u32*out,int w,int h){ for(u32 i=0;i<q->n;i++){ DLayer&d=q->l[i]; if(d.dst[2]<=0||d.dst[3]<=0)continue; Buf*b=d.flags&1?nullptr:buf_get(d.ino,0); AHBDesc a; void*mem=nullptr; if(!(d.flags&1)){ if(!b)continue; AHardwareBuffer_describe(b->b,&a); if((a.format!=1&&a.format!=2&&a.format!=0x2b)||AHardwareBuffer_lock(b->b,2,-1,nullptr,&mem)){ static int said; if(said++<5)LOG("picture: a layer of format %u is left out",a.format); continue; } }
  float kx=(float)q->w/(float)w,ky=(float)q->h/(float)h,dw=(float)d.dst[2],dh=(float)d.dst[3]; int turn=(int)(d.flags>>2&3); for(int y=0;y<h;y++){ float py=((float)y+.5f)*ky-(float)d.dst[1]; if(py<0||py>=(float)d.dst[3])continue; for(int x=0;x<w;x++){ float px=((float)x+.5f)*kx-(float)d.dst[0]; if(px<0||px>=(float)d.dst[2])continue; u32 c[4]={d.color&255,d.color>>8&255,d.color>>16&255,255};
      if(mem){ u32 s[4]={}; for(int j=0;j<9;j++){ float u=(px+(float)(j%3-1)*kx/3)/dw,v0=(py+(float)(j/3-1)*ky/3)/dh; unturn(turn,u,v0); int ux=d.crop[0]+(int)(u*(float)d.crop[2]),uy=d.crop[1]+(int)(v0*(float)d.crop[3]); if(ux<0)ux=0; if(uy<0)uy=0; if(ux>=(int)a.stride)ux=(int)a.stride-1; if(uy>=(int)a.h)uy=(int)a.h-1; u32 v=((u32*)mem)[(size_t)uy*a.stride+(size_t)ux]; if(a.format==0x2b){ s[0]+=v>>2&255; s[1]+=v>>12&255; s[2]+=v>>22&255; s[3]+=(v>>30)*85; } else { s[0]+=v&255; s[1]+=v>>8&255; s[2]+=v>>16&255; s[3]+=v>>24; } } for(int k=0;k<4;k++)c[k]=s[k]/9; if(d.flags&2||a.format==2)c[3]=255; }
      u32 al=(u32)(d.alpha*256),o=out[y*w+x],left=256-(c[3]*al>>8)*256/255,r=0; for(int k=0;k<3;k++){ u32 was=o>>(16-8*k)&255,v=(c[k]*(d.flags&1?c[3]*al/255:al)+was*left)>>8; r|=(v>255?255:v)<<(16-8*k); } out[y*w+x]=r|0xff000000; } } if(mem)AHardwareBuffer_unlock(b->b,nullptr); } }
struct Flight{ u64 seq; int n; struct{ SC*s; u64 old; int fd; }l[D_MAXL]; };
static void finish_flight(Flight*f){
  for(int i=0;i<f->n;i++){
    ASurfaceControl_release(f->l[i].s); if(f->l[i].fd>=0)close(f->l[i].fd);
    if(f->l[i].old)buf_drop(f->l[i].old,1,false);
  }
  tell(D_DONE,f->seq);
  delete f;
}
static void wait_flight_fences(Flight*f,int timeout_ms){
  pollfd pfds[D_MAXL]; int idx[D_MAXL]; int np=0;
  for(int i=0;i<f->n;i++)if(f->l[i].fd>=0){ pfds[np]={f->l[i].fd,1,0}; idx[np++]=i; }
  if(!np)return;
  timespec ts; clock_gettime(1,&ts); u64 end=(u64)ts.s*1000+(u64)ts.n/1000000+(u64)timeout_ms;
  while(np>0){
    clock_gettime(1,&ts); u64 now_ms=(u64)ts.s*1000+(u64)ts.n/1000000;
    int rem=now_ms<end?(int)(end-now_ms):0;
    int r=poll(pfds,(unsigned long)np,rem);
    if(r<0&&*__errno()==4)continue; // EINTR 继续等待，避免提前释放仍在扫描的旧缓冲
    if(r<=0)break;
    int left=0;
    for(int i=0;i<np;i++){
      if(pfds[i].rev){ close(f->l[idx[i]].fd); f->l[idx[i]].fd=-1; }
      else { pfds[left]=pfds[i]; idx[left]=idx[i]; left++; }
    }
    np=left;
  }
}
// 独立异步 ReleaseFence 回收队列与线程：避免在 SurfaceFlinger 回调线程池内阻塞 poll() 拖延后续帧提交
static Flight*rq[32]; static u32 rqh,rqt,rq_sig; static Lk rql; static bool rq_on;
static void quick();
static void*reaper(void*){
  quick();
  for(;;){
    u32 seen=__atomic_load_n(&rq_sig,__ATOMIC_ACQUIRE);
    Flight*f=nullptr;
    rql.lock();
    if(rqt!=rqh){ f=rq[rqt&31]; rq[rqt&31]=nullptr; rqt++; }
    rql.unlock();
    if(f){ wait_flight_fences(f,100); finish_flight(f); continue; }
    syscall(98,&rq_sig,0x80,seen,nullptr,nullptr,0);
  }
  return nullptr;
}
static void complete(void*p,Stats*st){
  Flight*f=(Flight*)p;
  pollfd pfds[D_MAXL]; int idx[D_MAXL]; int np=0;
  for(int i=0;i<f->n;i++){
    int fd=ASurfaceTransactionStats_getPreviousReleaseFenceFd(st,f->l[i].s);
    f->l[i].fd=fd;
    if(fd>=0){ pfds[np]={fd,1,0}; idx[np++]=i; }
  }
  // 先零阻塞探测是否已全部释放：命中则零延迟原地结束，不唤醒额外线程
  if(np>0&&poll(pfds,(unsigned long)np,0)>0){
    int left=0;
    for(int i=0;i<np;i++){
      if(pfds[i].rev){ close(f->l[idx[i]].fd); f->l[idx[i]].fd=-1; }
      else left++;
    }
    np=left;
  }
  if(np==0){ finish_flight(f); return; }
  bool queued=false;
  rql.lock();
  if(rq_on&&rqh-rqt<32){ rq[rqh++&31]=f; queued=true; }
  rql.unlock();
  if(queued){ __atomic_add_fetch(&rq_sig,1,__ATOMIC_RELEASE); syscall(98,&rq_sig,0x81,1,nullptr,nullptr,0); return; }
  wait_flight_fences(f,100); finish_flight(f);
}
// Every picture gets a refresh of the panel of its own. Given to Android as soon as they were finished, a fifth of the pictures of a fluent movement came in pairs for the
// same refresh: Android dropped the first of the two and the next refresh had none.
// 保证前置裕量至少为 l/2：t - l/3 恒大于 now + l/6，杜绝目标显示时间跌入过去并在相邻帧间大幅跳动
static u64 beat_at,beat_len=8333333,slot;
static u64 next_slot(){ timespec x; clock_gettime(1,&x); u64 now=(u64)x.s*1000000000+(u64)x.n,l=__atomic_load_n(&beat_len,__ATOMIC_RELAXED),b=__atomic_load_n(&beat_at,__ATOMIC_RELAXED),at=now+l/2; if(!b||now>b+1000000000)return 0; u64 t=b+(at>b?(at-b+l-1)/l:0)*l; if(slot&&now>slot+l*3)slot=0; if(t<slot+l/2)t+=l*((slot+l/2-t)/l+1); if(t>at+l*2)t=at; slot=t; return t>now+l/3?t-l/3:0; }
static Viewport viewport;
static bool layer(Tx*t,u32 i,const DLayer&d,int*fence,bool need_rate=false,float want_hz=0){
  SC*s=sc[i]; ARect dst=viewport.place({d.dst[0],d.dst[1],d.dst[0]+d.dst[2],d.dst[1]+d.dst[3]});
  if(!s||dst.l>=dst.r||dst.t>=dst.b)return false;
  Buf*b=d.flags&1?nullptr:buf_get(d.ino,1); if(!b&&!(d.flags&1)){ static int said; if(said++<10)LOG("unknown buffer %llu",(unsigned long long)d.ino); return false; }
  ASurfaceTransaction_setZOrder(t,s,(int)i+1); if(!shown[i]||need_rate){ ASurfaceTransaction_setVisibility(t,s,1); shown[i]=true; set_sc_rate(t,s,want_hz>0?want_hz:(float)eff_hz(),true); }
  if(b){
    ARect src={d.crop[0],d.crop[1],d.crop[0]+d.crop[2],d.crop[1]+d.crop[3]};
    if(!onsc[i]){ ASurfaceTransaction_setCrop(t,s,{}); ASurfaceTransaction_setColor(t,s,0,0,0,0,0); }
    ASurfaceTransaction_setBuffer(t,s,b->b,fence?*fence:-1); if(fence)*fence=-1;
    ASurfaceTransaction_setGeometry(t,s,src,dst,viewport.turned(d.flags>>2&3)); ASurfaceTransaction_setBufferTransparency(t,s,d.flags&2?2:1); ASurfaceTransaction_setBufferAlpha(t,s,d.alpha); light(t,s,i,d.over); onsc[i]=d.ino;
  } else {
    // A colour has no buffer to bound it, so give it its own crop.
    ARect bounds={0,0,dst.r-dst.l,dst.b-dst.t};
    ASurfaceTransaction_setBuffer(t,s,nullptr,-1); ASurfaceTransaction_setGeometry(t,s,bounds,dst,0); ASurfaceTransaction_setCrop(t,s,bounds); ASurfaceTransaction_setBufferTransparency(t,s,d.alpha>=1.f?2:0); ASurfaceTransaction_setBufferAlpha(t,s,1);
    ASurfaceTransaction_setColor(t,s,(d.color&255)/255.f,(d.color>>8&255)/255.f,(d.color>>16&255)/255.f,d.alpha,0); onsc[i]=0;
  }
  return true;
}
// The picture goes to Android only when the GPU has finished it: with the fence alone the panel showed pictures that were still being drawn (flicker that no recording shows).
// 多图层批量 poll 等待所有 GPU acquire fence，完成后立即关闭已就绪 fd 并以 -1 提交，省去跨 Binder 传递冗余 sync_file 的内核开销
static void beat_wake();
static void show(DMsg&m,int*fds,int nf){
  timespec t0; clock_gettime(1,&t0); u64 start_ns=(u64)t0.s*1000000000+(u64)t0.n;
  if(nf>0){
    pollfd pfds[D_MAXL+1]; int idx[D_MAXL+1]; int np=0;
    for(int i=0;i<nf;i++)if(fds[i]>=0){ pfds[np]={fds[i],1,0}; idx[np++]=i; }
    u64 end=start_ns/1000000+1000;
    while(np>0){
      timespec ts; clock_gettime(1,&ts); u64 now_ms=(u64)ts.s*1000+(u64)ts.n/1000000;
      int rem=now_ms<end?(int)(end-now_ms):0;
      int r=poll(pfds,(unsigned long)np,rem);
      if(r<0&&*__errno()==4)continue; // EINTR 继续等待，防止未完成绘制的缓冲提前送显导致闪屏
      if(r<=0)break;
      int left=0;
      for(int i=0;i<np;i++){
        if(pfds[i].rev){ close(fds[idx[i]]); fds[idx[i]]=-1; }
        else { pfds[left]=pfds[i]; idx[left]=idx[i]; left++; }
      }
      np=left;
    }
  }
  if(pace&&pace*2<=HZ){ static u64 before; timespec x; clock_gettime(1,&x); u64 at=(u64)x.s*1000000000+(u64)x.n,next=before+1000000000/(u32)pace; if(next>at&&next-at<100000000){ usleep((u32)((next-at)/1000)); at=next; } before=at; } // small, in the app's pages: HarmonyOS waits with the next picture until this one was taken
  __atomic_store_n(&last_show_ns,start_ns,__ATOMIC_RELEASE);
  // 若 poll 1000ms 超时仍有未完成 acquire fence，将其原样传给 SurfaceFlinger 同步等待，绝不当作已完成(-1)提前送显造成闪屏
  sl.lock(); if(m.n>D_MAXL)m.n=D_MAXL; if(!frames++)LOG("first picture: %u layers",m.n); { timespec x; clock_gettime(1,&x); __atomic_store_n(&pulse,((u64)x.s*1000000+(u64)x.n/1000)<<20|(frames&0xfffff),__ATOMIC_RELAXED); } now_n=m.n; memcpy(now_l,m.l,m.n*sizeof(DLayer)); if(!visible||!root){ sl.unlock(); for(int i=0;i<nf;i++)if(fds[i]>=0)close(fds[i]); tell(D_DONE,m.seq); return; }
  bool need_rate=!__atomic_load_n(&ltpo_active,__ATOMIC_ACQUIRE);
  float want_hz=(float)eff_hz();
  Tx*t=ASurfaceTransaction_create(); Flight*f=new Flight; f->seq=m.seq; bool used[D_MAXL+1]={};
  for(u32 i=0;i<m.n;i++){ DLayer&d=m.l[i]; u64 old=onsc[i];
    int*fp=(d.fence>=0&&d.fence<nf&&fds[d.fence]>=0)?&fds[d.fence]:nullptr;
    if(!layer(t,i,d,fp,need_rate,want_hz))continue;
    f->l[f->n++]={sc[i],old,-1}; used[i]=true; }
  for(int i=0;i<D_MAXL;i++)if(!used[i]&&shown[i]){ ASurfaceTransaction_setVisibility(t,sc[i],0); ASurfaceTransaction_setBuffer(t,sc[i],nullptr,-1); f->l[f->n++]={sc[i],onsc[i],-1}; onsc[i]=0; shown[i]=false; }
  for(int i=0;i<f->n;i++)ASurfaceControl_acquire(f->l[i].s);
  if(u64 at=next_slot())ASurfaceTransaction_setDesiredPresentTime(t,(long)at); ASurfaceTransaction_setOnComplete(t,f,complete); ASurfaceTransaction_apply(t); ASurfaceTransaction_delete(t);
  if(need_rate)__atomic_store_n(&ltpo_active,1,__ATOMIC_RELEASE);
  sl.unlock();
  if(need_rate)beat_wake();
  for(int i=0;i<nf;i++)if(fds[i]>=0)close(fds[i]);
  // 连续动画帧真实工作耗时上报：取消过度压低上报(原 0.78*period)，避免 ColorOS 等激进调度 ROM 误判轻载锁小核导致卡顿
  if(!pace||pace>=60){
    timespec t1; clock_gettime(1,&t1); u64 done_ns=(u64)t1.s*1000000000+(u64)t1.n;
    u64 period=__atomic_load_n(&beat_len,__ATOMIC_RELAXED);
    int eh=eff_hz(); u64 eff_period=eh>0?1000000000ull/(u64)eh:period;
    if(eff_period>period)period=eff_period;
    u64 wait_ns=done_ns>start_ns?done_ns-start_ns:0;
    u64 vs=__atomic_load_n(&beat_at,__ATOMIC_RELAXED);
    u64 gap_ns=adpf.last_frame_ns&&done_ns>adpf.last_frame_ns?done_ns-adpf.last_frame_ns:0;
    if(gap_ns>0&&gap_ns<60000000){
      u64 phase_ns=(done_ns>vs&&done_ns-vs<period*3/2)?(done_ns-vs):wait_ns;
      u64 raw_work=wait_ns>phase_ns?wait_ns:phase_ns;
      if(gap_ns<=period+1500000&&wait_ns<period*6/10){
        u64 calm=period*92/100;
        if(raw_work>calm)raw_work=calm;
      }
      u64 cap_work=period*17/10;
      if(raw_work>cap_work)raw_work=cap_work;
      adpf_report(raw_work,period);
    }
    adpf.last_frame_ns=done_ns;
  }
}
// A new surface shows at once what the last one showed: HarmonyOS itself draws again only when something changes.
static void again(){ timespec x; clock_gettime(1,&x); __atomic_store_n(&last_show_ns,(u64)x.s*1000000000+(u64)x.n,__ATOMIC_RELEASE); float hz=(float)eff_hz(); Tx*t=ASurfaceTransaction_create(); ASurfaceTransaction_setCrop(t,root,viewport.place({0,0,W,H}));
  for(u32 i=0;i<now_n;i++)layer(t,i,now_l[i],nullptr,true,hz);
  ASurfaceTransaction_apply(t); ASurfaceTransaction_delete(t); __atomic_store_n(&ltpo_active,1,__ATOMIC_RELEASE); }
// Same surface, new size/rotation: move existing layers without re-binding buffers or leaking pins.
static void refit(){ Tx*t=ASurfaceTransaction_create(); ASurfaceTransaction_setCrop(t,root,viewport.place({0,0,W,H}));
  for(u32 i=0;i<now_n;i++){
    if(!shown[i]||!sc[i])continue;
    const DLayer&d=now_l[i]; ARect dst=viewport.place({d.dst[0],d.dst[1],d.dst[0]+d.dst[2],d.dst[1]+d.dst[3]});
    if(dst.l>=dst.r||dst.t>=dst.b){ ASurfaceTransaction_setVisibility(t,sc[i],0); shown[i]=false; continue; }
    if(d.flags&1){ ARect bounds={0,0,dst.r-dst.l,dst.b-dst.t}; ASurfaceTransaction_setGeometry(t,sc[i],bounds,dst,0); ASurfaceTransaction_setCrop(t,sc[i],bounds); }
    else { ARect src={d.crop[0],d.crop[1],d.crop[0]+d.crop[2],d.crop[1]+d.crop[3]}; ASurfaceTransaction_setGeometry(t,sc[i],src,dst,viewport.turned(d.flags>>2&3)); }
  }
  ASurfaceTransaction_apply(t); ASurfaceTransaction_delete(t); }
static bool unseen; // while HarmonyOS starts it is told to draw, slowly, though no surface is there: without the beat its start stands still at the first picture
static void*beat_looper; static u32 beat_armed;
static void beat_wake(){ void*lp=__atomic_load_n(&beat_looper,__ATOMIC_ACQUIRE); if(lp)ALooper_wake(lp); }
static bool cached();
static bool allow_ltpo_relax(){
  // 性能模式、显式稳帧模式或非 Mali（部分高通 LTPO 面板频繁 0↔120Hz 切档闪屏）禁用静止期归零
  return __atomic_load_n(&perf_mode,__ATOMIC_RELAXED)!=1 && __atomic_load_n(&steady_mode,__ATOMIC_RELAXED)==0 && cached();
}
static void ltpo_relax(){
  if(!allow_ltpo_relax())return;
  sl.lock();
  if(visible&&root&&__atomic_load_n(&ltpo_active,__ATOMIC_ACQUIRE)&&(pace==0||pace>=60)){
    Tx*t=ASurfaceTransaction_create();
    for(int i=0;i<D_MAXL;i++)if(shown[i]&&sc[i])set_sc_rate(t,sc[i],0.f,false);
    ASurfaceTransaction_apply(t); ASurfaceTransaction_delete(t);
    __atomic_store_n(&ltpo_active,0,__ATOMIC_RELEASE);
  }
  sl.unlock();
}
static void beat(u64 t,void*c){
  bool vis=__atomic_load_n(&visible,__ATOMIC_ACQUIRE)&&!__atomic_load_n(&off,__ATOMIC_ACQUIRE);
  bool un=__atomic_load_n(&unseen,__ATOMIC_ACQUIRE);
  // 首帧到达前始终保持 VSync，杜绝开机过渡期因 D_VSYNC_CTL(0) 门控错位永久停帧
  bool no_pic=__atomic_load_n(&frames,__ATOMIC_RELAXED)==0;
  bool vw=__atomic_load_n(&vsync_wanted,__ATOMIC_ACQUIRE)!=0||no_pic;
  if(!vis&&!un){
    __atomic_store_n(&beat_armed,0,__ATOMIC_RELEASE);
    return;
  }
  if(!un){
    if(vw)vsync_tail=3;
    else if(vsync_tail>0)vsync_tail--;
    else {
      __atomic_store_n(&beat_armed,0,__ATOMIC_RELEASE);
      return;
    }
  }
  AChoreographer_postFrameCallback64(c,beat,c);
  u64 prev=__atomic_load_n(&beat_at,__ATOMIC_RELAXED); u64 d=prev&&t>prev?t-prev:0;
  if(d>4000000&&d<36000000){ u64 cur=__atomic_load_n(&beat_len,__ATOMIC_RELAXED); u64 diff=d>cur?d-cur:cur-d; u64 next=diff*6<cur?(cur*3+d)/4:d; __atomic_store_n(&beat_len,next,__ATOMIC_RELAXED); }
  __atomic_store_n(&beat_at,t,__ATOMIC_RELAXED);
  static u32 acc;
  u64 blen=__atomic_load_n(&beat_len,__ATOMIC_RELAXED);
  u32 per=(u32)((1000000000+blen/2)/blen); if(!per)per=60;
  u32 want=vis?(u32)eff_hz():30u;
  bool fire=false;
  if(!want||want>=per){ acc=0; fire=true; }
  else { acc+=want; if(acc>=per){ acc-=per; fire=true; } }
  if((un||(vis&&vw))&&fire)tell(D_VSYNC,t);
}
// Hardly any work, but the picture waits for it: like Android's own display threads (nice -8)
static void quick(){ syscall(140,0,0,-8); }
static void*beats(void*){
  quick(); void*lp=ALooper_prepare(0); void*c=AChoreographer_getInstance();
  __atomic_store_n(&beat_looper,lp,__ATOMIC_RELEASE);
  for(;;){
    bool vis=__atomic_load_n(&visible,__ATOMIC_ACQUIRE)&&!__atomic_load_n(&off,__ATOMIC_ACQUIRE);
    bool un=__atomic_load_n(&unseen,__ATOMIC_ACQUIRE);
    bool no_pic=__atomic_load_n(&frames,__ATOMIC_RELAXED)==0;
    bool vw=__atomic_load_n(&vsync_wanted,__ATOMIC_ACQUIRE)!=0||no_pic;
    bool need_beat=un||(vis&&vw);
    if(need_beat&&!__atomic_load_n(&beat_armed,__ATOMIC_ACQUIRE)){
      __atomic_store_n(&beat_armed,1,__ATOMIC_RELEASE);
      AChoreographer_postFrameCallback64(c,beat,c);
    }
    int wait_ms=-1;
    // 静止释放高刷等待放宽至 3000 ms，避免频繁 LTPO 切档引起闪屏或掉帧锁 60 Hz
    if(!__atomic_load_n(&beat_armed,__ATOMIC_ACQUIRE)&&vis&&__atomic_load_n(&ltpo_active,__ATOMIC_ACQUIRE)&&(pace==0||pace>=60)&&allow_ltpo_relax()){
      timespec x; clock_gettime(1,&x); u64 now_ns=(u64)x.s*1000000000+(u64)x.n;
      u64 last=__atomic_load_n(&last_show_ns,__ATOMIC_ACQUIRE);
      if(now_ns>=last+3000000000ull)ltpo_relax();
      else wait_ms=(int)((last+3000000000ull-now_ns)/1000000ull)+10;
    }
    ALooper_pollOnce(wait_ms,nullptr,nullptr,nullptr);
  }
  return nullptr;
}
// ---- those who ask ----
// 在 native_handle_t 的多个 fd 中严格定位满足容量要求的像素 dma-buf：通过 fstat(st_size, 偏移 48 字节即 st[6]) 避免改写 f_pos，找不到一律返回 -1 不回退私有 fd
static int pixels(const NH*h,u64 min_size){ for(int i=0;h&&i<h->numFds;i++){ int fd=h->data[i]; if(fd<0)continue; char p[40],l[32]; snprintf(p,sizeof p,"/proc/self/fd/%d",fd); ssize_t n=readlink(p,l,sizeof l); bool dma=(n>=7&&!memcmp(l,"/dmabuf",7))||(n>=17&&!memcmp(l,"anon_inode:dmabuf",17)); if(!dma)continue; u64 st[32]; if(!fstat(fd,st)&&st[6]>=min_size)return fd; } return -1; }
// CPU_READ_OFTEN | CPU_WRITE_OFTEN (0x33) 可申请 cached 缓冲；Mali/联发科设备必须使用 cached 缓冲以防非缓存内存原子操作触发 SError 整机重启
static bool cached(){ static int k=-1; int v=__atomic_load_n(&k,__ATOMIC_ACQUIRE); if(v<0){ char l[8]; v=readlink("/sys/class/misc/mali0",l,sizeof l)>0||!access("/dev/mali0",0)?1:0; __atomic_store_n(&k,v,__ATOMIC_RELEASE); } return v!=0; }
static void alloc(int s,DMsg&m){ u32 bpp=d_bpp(m.fmt); u64 need=d_meta_off(m.size)+D_META; u32 rows=(u32)((need+m.stride-1)/m.stride); AHBDesc d; memset(&d,0,sizeof d); d.w=m.stride/bpp; d.h=rows; d.layers=1; d.format=d_android(m.fmt); d.usage=(cached()?0x33:0x22)|0x100|0x200|0x800; AHB*b=nullptr; int fd=-1,e=AHardwareBuffer_allocate(&d,&b); if(!e){ AHardwareBuffer_describe(b,&d); const NH*h=AHardwareBuffer_getNativeHandle(b); const int mem=pixels(h,need); u64 st[32]; if(d.stride*bpp==m.stride&&mem>=0&&!fstat(mem,st)&&st[6]>=need){ fd=mem; Buf*q=new Buf; q->ino=st[1]; q->b=b; q->w=(u32)m.w; q->h=(u32)m.h; bl.lock(); q->next=bufs[q->ino&255]; bufs[q->ino&255]=q; nbuf++; bl.unlock(); m.seq=q->ino; } else { LOG("%dx%d format %u: row %u (want %u) mem %d need %llu",m.w,m.h,m.fmt,d.stride*bpp,m.stride,mem,(unsigned long long)need); AHardwareBuffer_release(b); } } else LOG("%dx%d format %u: %d",m.w,m.h,m.fmt,e); put(s,m,D_HEAD,fd); }
// ---- sound: AAudio takes the samples straight out of the memory shared with HarmonyOS' driver (protocol/pcm.h) ----
struct Snd{ DRing*r; size_t len; AA*a; u32 fb,rate,part,least,most,skips,calls,dry,xruns; long calm; bool on,cut; };
// How much lies ready between HarmonyOS and Android: three parts of 20 ms. Each time it was not enough one more, and after a quiet minute one less, but never again as little as was too little.
static void depth(Snd*q,bool dry){ DRing*r=q->r; const u32 f=r->fill; if(dry){ q->dry++; if(q->cut){ q->least=f+q->part<q->most?f+q->part:q->most; q->cut=false; } if(f+q->part<=q->most)__atomic_store_n(&r->fill,f+q->part,__ATOMIC_RELEASE); q->calm=0; } else if(q->calm>(long)q->rate*60){ q->calm=0; if(f>=q->least+q->part){ __atomic_store_n(&r->fill,f-q->part,__ATOMIC_RELEASE); q->cut=true; } } }
static int feed(AA*a,void*p,void*out,int n){ Snd*q=(Snd*)p; DRing*r=q->r; u8*o=(u8*)out,*d=(u8*)r+4096; u32 sk=__atomic_load_n(&r->skips,__ATOMIC_ACQUIRE),rd=r->rd; if(sk!=q->skips){ q->skips=sk; if((int)(r->skip-rd)>0)rd=r->skip; q->on=false; }
  u32 have=__atomic_load_n(&r->wr,__ATOMIC_ACQUIRE)-rd,want=(u32)n; const bool last=__atomic_load_n(&r->last,__ATOMIC_ACQUIRE); if(!q->on&&(have+q->part>=r->fill||(have&&last)))q->on=true; if(q->on){ q->calm+=n; while(want&&have){ u32 at=rd%r->cap,k=want<have?want:have; if(k>r->cap-at)k=r->cap-at; memcpy(o,d+(size_t)at*q->fb,(size_t)k*q->fb); o+=(size_t)k*q->fb; rd+=k; want-=k; have-=k; } }
  if(want){ memset(o,0,(size_t)want*q->fb); if(q->on&&!last)depth(q,true); q->on=false; } else depth(q,false); __atomic_store_n(&r->rd,rd,__ATOMIC_RELEASE); __atomic_add_fetch(&r->tick,1,__ATOMIC_RELEASE); if(have+q->part<=r->fill||last)syscall(98,&r->tick,1,1,nullptr,nullptr,0);
  if(!(q->calls++&15)){ long f,t; if(!AAudioStream_getTimestamp(a,1,&f,&t)){ timespec x; clock_gettime(1,&x); long h=AAudioStream_getFramesWritten(a)+n-(f+(x.s*1000000000+x.n-t)*(long)q->rate/1000000000); r->hw=h>0&&h<(long)q->rate?(u32)h:0; } else r->hw=(u32)AAudioStream_getBufferSizeInFrames(a);
    const u32 xr=(u32)AAudioStream_getXRunCount(a); if(xr>q->xruns){ q->xruns=xr; AAudioStream_setBufferSizeInFrames(a,AAudioStream_getBufferSizeInFrames(a)+AAudioStream_getFramesPerBurst(a)); } } return 0; }
static void lost(AA*,void*p,int e){ Snd*q=(Snd*)p; LOG("sound ends: %s",AAudio_convertResultToText(e)); __atomic_store_n(&q->r->dead,1,__ATOMIC_RELEASE); __atomic_add_fetch(&q->r->tick,1,__ATOMIC_RELEASE); syscall(98,&q->r->tick,1,1,nullptr,nullptr,0); } // the driver connects again, then to where the sound goes now
static void sound_end(Snd*q){ if(!q)return; if(q->a){ AAudioStream_close(q->a); if(q->part)LOG("sound ends: ran dry %u times, Android %u times, %u ms kept ready, %u ms inside Android",q->dry,q->xruns,q->r->fill*1000/q->rate,q->r->hw*1000/q->rate); } if(q->r)munmap(q->r,q->len); delete q; }
// the microphone: what HarmonyOS does not fetch in time is lost, the newest first
static int hear(AA*,void*p,void*in,int n){ Snd*q=(Snd*)p; DRing*r=q->r; const u8*i=(const u8*)in; u8*d=(u8*)r+4096; u32 w=r->wr,room=r->cap-(w-__atomic_load_n(&r->rd,__ATOMIC_ACQUIRE)),k=(u32)n<room?(u32)n:room; while(k){ u32 at=w%r->cap,c=k<r->cap-at?k:r->cap-at; memcpy(d+(size_t)at*q->fb,i,(size_t)c*q->fb); i+=(size_t)c*q->fb; w+=c; k-=c; } __atomic_store_n(&r->wr,w,__ATOMIC_RELEASE); __atomic_add_fetch(&r->tick,1,__ATOMIC_RELEASE); syscall(98,&r->tick,1,1,nullptr,nullptr,0); return 0; }
static Snd*sound(int s,DMsg&m){ const bool mic=m.type==D_MIC; Snd*q=new Snd; int fd=-1,e=-1; u32 bytes=m.fmt==1?2:m.fmt==3?3:4; if(m.w>=8000&&m.w<=384000&&m.h>0&&m.h<=8&&m.fmt>=1&&m.fmt<=4&&m.stride==bytes*(u32)m.h){ u32 cap=1024; while(cap<(u32)m.w/(mic?12:4))cap*=2; q->fb=m.stride; q->rate=(u32)m.w; if(!mic){ q->part=m.n&&m.n<=cap/8?m.n:cap/8; q->least=q->part*3; q->most=cap; } q->len=4096+(size_t)cap*q->fb;
    fd=memfd_create("msh sound",1); void*p=fd>=0&&!ftruncate(fd,(long)q->len)?mmap(nullptr,q->len,3,1,fd,0):(void*)-1; if(p!=(void*)-1){ q->r=(DRing*)p; q->r->cap=cap; q->r->fill=q->least; AAB*b; if(!(e=AAudio_createStreamBuilder(&b))){ AAudioStreamBuilder_setFormat(b,(int)m.fmt); AAudioStreamBuilder_setSampleRate(b,m.w); AAudioStreamBuilder_setChannelCount(b,m.h); if(mic){ AAudioStreamBuilder_setDirection(b,1); AAudioStreamBuilder_setInputPreset(b,5); } else AAudioStreamBuilder_setPerformanceMode(b,12); /* low latency: without it a phone may choose the way made for saving power, 150 ms long, that takes 80 ms at a sip */ AAudioStreamBuilder_setDataCallback(b,mic?hear:feed,q); AAudioStreamBuilder_setErrorCallback(b,lost,q); e=AAudioStreamBuilder_openStream(b,&q->a); if(e)q->a=nullptr; AAudioStreamBuilder_delete(b); if(!e&&!mic){ const int sip=AAudioStream_getFramesPerBurst(q->a); if(sip>0&&(u32)sip>q->part){ q->least=(u32)sip*2+q->part; if(q->least>cap)q->least=cap; q->r->fill=q->least; } /* more than what is there at once would never come whole */ if(sip>0&&AAudioStream_getPerformanceMode(q->a)==12)AAudioStream_setBufferSizeInFrames(q->a,sip*3>m.w/100?sip*3:m.w/100); LOG("sound: Android takes %d frames at a time, %d ready inside it, way %d",sip,AAudioStream_getBufferSizeInFrames(q->a),AAudioStream_getPerformanceMode(q->a)); } if(!e)e=AAudioStream_requestStart(q->a); } } }
  LOG("%s: %d Hz, %d channels, format %u: %s",mic?"microphone":"sound",m.w,m.h,m.fmt,e?AAudio_convertResultToText(e):"open"); if(e){ sound_end(q); q=nullptr; } m.size=q?q->len:0; put(s,m,D_HEAD,q?fd:-1); if(fd>=0)close(fd); return q; }
#include "video.h"
// memory for a picture that is never shown (D_PLAIN). The file keeps it, the buffer's own object is not needed.
static void plain(int s,DMsg&m){ AHBDesc d; memset(&d,0,sizeof d); d.w=(u32)m.size; d.h=d.layers=1; d.format=0x21; d.usage=3|0x30|1u<<24; AHB*b=nullptr; int fd=-1,e=m.size&&m.size<1u<<31?AHardwareBuffer_allocate(&d,&b):-22; if(!e){ const NH*h=AHardwareBuffer_getNativeHandle(b); int mem=pixels(h,m.size); u64 st[32]; if(mem>=0&&!fstat(mem,st)&&st[6]>=m.size)fd=mem; } if(fd<0)LOG("%llu bytes: %d",(unsigned long long)m.size,e); put(s,m,D_HEAD,fd); if(b)AHardwareBuffer_release(b); }
// ---- vibrator: HarmonyOS' vibrator VDI sends VibMsg packets (protocol/vib.h); a daemon thread in Main.java reads them via vibNext() ----
static Lk vl; static VibMsg vib_q[16]; static u32 vib_qh,vib_qt,vib_seq,vib_conns;
// 16 槽环形队列吸收突发；满时淘汰最旧的非 VIB_STOP 项以保住 STOP 不丢且保持 FIFO 顺序，连续重复 STOP 合并
static void vib_push(const VibMsg&q){
  VibMsg v=q; if(v.count>VIB_MAX_STEPS)v.count=VIB_MAX_STEPS;
  bool added=false; vl.lock();
  u32 n=vib_qh-vib_qt;
  if(n>0&&v.op==VIB_STOP&&vib_q[(vib_qh-1)&15].op==VIB_STOP){ vl.unlock(); return; }
  if(n<16){ vib_q[vib_qh++&15]=v; added=true; }
  else {
    int drop=-1;
    for(u32 j=0;j<16;j++)if(vib_q[(vib_qt+j)&15].op!=VIB_STOP){ drop=(int)j; break; }
    if(drop>=0){ for(u32 j=(u32)drop;j<15;j++)vib_q[(vib_qt+j)&15]=vib_q[(vib_qt+j+1)&15]; vib_q[(vib_qh-1)&15]=v; added=true; }
  }
  if(added)__atomic_add_fetch(&vib_seq,1,__ATOMIC_RELEASE);
  vl.unlock(); if(added)syscall(98,&vib_seq,129,1,nullptr,nullptr,0);
}
static void vib_serve(int s){ __atomic_add_fetch(&vib_conns,1,__ATOMIC_ACQ_REL); VibMsg q; for(;;){ iovec v={&q,sizeof q}; msghdr h; memset(&h,0,sizeof h); h.iov=&v; h.iovlen=1; ssize_t r; do r=recvmsg(s,&h,0x40000000); while(r<0&&*__errno()==4); if(r<(ssize_t)sizeof q)break; vib_push(q); } if(__atomic_sub_fetch(&vib_conns,1,__ATOMIC_ACQ_REL)==0){ VibMsg stop; memset(&stop,0,sizeof stop); stop.op=VIB_STOP; vib_push(stop); } }
// ---- sensors: HarmonyOS' sensor VDI sends SenCmd over MSHDISP (protocol/sen.h); Main.java answers with SensorManager events ----
static Lk sen_sl,sen_ql; static int sen_fd=-1; static SenInfo sen_cat[SEN_MAX]; static int sen_ncat;
static SenCmd sen_q[32]; static u32 sen_qh,sen_qt,sen_seq;
static void sen_cmd_push(const SenCmd&q){ sen_ql.lock(); if(sen_qh-sen_qt<32)sen_q[sen_qh++&31]=q; __atomic_add_fetch(&sen_seq,1,__ATOMIC_RELEASE); sen_ql.unlock(); syscall(98,&sen_seq,129,1,nullptr,nullptr,0); }
static void sen_serve(int s){ sen_sl.lock(); sen_fd=s; sen_sl.unlock(); SenCmd q; for(;;){ iovec v={&q,sizeof q}; msghdr h; memset(&h,0,sizeof h); h.iov=&v; h.iovlen=1; ssize_t r; do r=recvmsg(s,&h,0x40000000); while(r<0&&*__errno()==4); if(r<(ssize_t)sizeof q)break;
    if(q.op==SEN_LIST){ sen_sl.lock(); int n=sen_ncat; SenInfo tmp[SEN_MAX]; if(n>0)memcpy(tmp,sen_cat,(size_t)n*sizeof(SenInfo)); sen_sl.unlock(); u8 zero=0; iovec ov={n>0?(void*)tmp:(void*)&zero,n>0?(size_t)n*sizeof(SenInfo):1}; msghdr oh; memset(&oh,0,sizeof oh); oh.iov=&ov; oh.iovlen=1; sendmsg(s,&oh,0x4000); }
    else if(q.op==SEN_ENABLE||q.op==SEN_DISABLE||q.op==SEN_BATCH)sen_cmd_push(q); }
  sen_sl.lock(); if(sen_fd==s)sen_fd=-1; sen_sl.unlock(); SenCmd rst={SEN_RESET,0,0,0}; sen_cmd_push(rst); }
// how bright HarmonyOS wants the panel; -1 when it has ended
static const int LF=eventfd(0,02000000); static int lit_n=-1; static void lit(int n){ __atomic_store_n(&lit_n,n,__ATOMIC_RELEASE); u64 o=1; write(LF,&o,8); }
static void*serve(void*p){ int s=(int)(long)p; DMsg*m=new DMsg; Snd*snd=nullptr; int fds[D_MAXL+1]; for(;;){ int n=get(s,*m,fds,D_MAXL+1); if(n<0)break; if(m->type==D_ALLOC)alloc(s,*m); else if(m->type==D_PLAIN)plain(s,*m); else if(m->type==D_VSYNC_CTL){ u32 want=(m->n||__atomic_load_n(&frames,__ATOMIC_RELAXED)==0)?1u:0u; __atomic_store_n(&vsync_wanted,want,__ATOMIC_RELEASE); if(want)beat_wake(); } else if(m->type==D_POWER){ if(m->n&&!__atomic_load_n(&off,__ATOMIC_ACQUIRE))let_go(__atomic_exchange_n(&slept,hold(),__ATOMIC_ACQ_REL)); __atomic_store_n(&off,m->n!=0,__ATOMIC_RELEASE); if(m->n){ adpf.l.lock(); adpf_close_locked(); adpf.l.unlock(); } else { __atomic_store_n(&vsync_wanted,1u,__ATOMIC_RELEASE); beat_wake(); } LOG("HarmonyOS' screen: %s",off?"off":"on"); } else if(m->type==D_LIGHT)lit((int)m->n); else if(m->type==D_AUDIO||m->type==D_MIC){ sound_end(snd); snd=sound(s,*m); } else if(m->type==D_CAMERA){ static void(*go)(int); if(!go)if(void*l=dlopen("libcam.so",2))go=(void(*)(int))dlsym(l,"cam_serve"); for(int i=0;i<n;i++)close(fds[i]); if(go)go(s); break; } else if(m->type==D_VIBRATOR){ for(int i=0;i<n;i++)close(fds[i]); vib_serve(s); break; } else if(m->type==D_SENSOR){ for(int i=0;i<n;i++)close(fds[i]); sen_serve(s); break; } else if(m->type==D_VIDEO){ video(s,*m,n?fds[0]:-1); for(int i=0;i<n;i++)close(fds[i]); break; } else if(m->type==D_FREE)buf_drop(m->seq,0,true); else if(m->type==D_SHOW){ show(*m,fds,n); continue; } else if(m->type==D_DISPLAY){ while(!W)usleep(20000); m->type=D_HELLO; m->w=W; m->h=H; m->hz=HZ; m->dpi=DPI; put(s,*m,D_HEAD,-1); quick(); cl.lock(); comp=s; cl.unlock(); LOG("display driver connected: %dx%d %d Hz",W,H,HZ); } for(int i=0;i<n;i++)close(fds[i]); }
  cl.lock(); if(comp==s)comp=-1; cl.unlock(); sound_end(snd); close(s); delete m; return nullptr; }
struct DoorArg{ int fd; u64 gen; };
static Lk l_lk; static int l_cur=-1; static u64 l_gen=0; static bool l_door=false; // l_cur 是否有存活 door 负责 close
// door 线程拥有自己捕获的监听 fd：只在退出前由本线程 close 一次；已 accept 的客户端由各自 serve 线程继续服务，换代时不误关
static void*door(void*p){
  DoorArg*da=(DoorArg*)p; int l=da->fd; u64 gen=da->gen; delete da;
  for(;;){
    l_lk.lock(); bool cur=(gen==l_gen); l_lk.unlock();
    if(!cur)break;
    pollfd pf={l,1,0}; int pr=poll(&pf,1,200); // 200 ms 超时兜底：即使 AF_UNIX 的 shutdown 未唤醒阻塞点也必定按期检查代际
    if(pr<0){ if(*__errno()!=4)usleep(10000); continue; } // EINTR 立即重试，其余 poll 错误短暂退避
    if(pr==0)continue;
    int s=accept4(l,nullptr,nullptr,02000000);
    if(s<0){
      int e=*__errno();
      l_lk.lock(); cur=(gen==l_gen); l_lk.unlock();
      if(!cur)break; // 代际已变：shutdown/close 唤醒后立即退出清理
      if(e==4)continue; // EINTR 且代际未变：继续 accept
      if(e==11||e==103){ usleep(1000); continue; } // EAGAIN/EWOULDBLOCK/ECONNABORTED 瞬态错误
      if(e==22||e==107||e==9)break; // EINVAL/ENOTCONN/EBADF：代际未变但 fd 本身异常，退出并回收避免 100% 忙转
      usleep(10000); continue;
    }
    l_lk.lock(); cur=(gen==l_gen); l_lk.unlock();
    if(!cur){ close(s); break; }
    u32 who[3]={0,~0u,0},n=12; getsockopt(s,1,17,who,&n); long t; if(who[1]!=getuid()||pthread_create(&t,nullptr,serve,(void*)(long)s))close(s);
  }
  // close 放在 l_lk 内并在之后不再触碰 l：与 listen 锁内 shutdown(old) 互斥，彻底消除 close 后 fd 号复用被误操作
  l_lk.lock();
  if(gen==l_gen){ l_cur=-1; l_door=false; }
  close(l);
  l_lk.unlock();
  return nullptr;
}
// the address: the one the runtime makes of MSHDISP (runtime/sys.cc, sun()), with the number of this run of HarmonyOS in it
J int Java_moe_n4tsu_ash_Main_listen(void*,void*,long magic){
  static bool on;
  int nfd=socket(1,5|02000000,0);
  if(nfd<0){ int e=*__errno(); LOG("listen socket: %d",e); return e; }
  struct{ unsigned short fam; char p[108]; }a; memset(&a,0,sizeof a); a.fam=1; a.p[1]='m'; for(int i=0;i<8;i++)a.p[2+i]="0123456789abcdef"[(u64)magic>>(60-4*i)&15]; size_t k=strlen(MSHDISP); memcpy(a.p+10,MSHDISP,k);
  if(bind(nfd,&a,(u32)(2+10+k))||listen(nfd,64)){ int e=*__errno(); LOG("listen: %d",e); close(nfd); return e; } // 失败关闭新 fd 且不破坏仍在工作的旧监听
  DoorArg*da=new DoorArg; da->fd=nfd; da->gen=0;
  l_lk.lock();
  da->gen=l_gen+1; long t=0;
  int pr=pthread_create(&t,nullptr,door,(void*)da);
  if(pr){ l_lk.unlock(); delete da; close(nfd); LOG("listen door: %d",pr); return pr; } // 创建失败回收新 fd，旧监听保持原样
  pthread_detach(t); // 持 l_lk 期间 door 尚不能退出，确保 detach 生效、退出后线程资源可回收
  int old=l_cur; bool old_door=l_door;
  l_gen=da->gen; l_cur=nfd; l_door=true;
  // 在 l_lk 内唤醒或关闭旧监听：有 door 认领时只 shutdown 唤醒，由旧 door 自己 close；无 door 认领时直接 close 防漏
  if(old>=0){ if(old_door)shutdown(old,SHUT_RDWR); else close(old); }
  if(!on){ on=true; rql.lock(); rq_on=true; rql.unlock(); pthread_create(&t,nullptr,reaper,nullptr); pthread_create(&t,nullptr,beats,nullptr); }
  l_lk.unlock();
  return 0;
}
J int Java_moe_n4tsu_ash_Main_asleep(void*,void*){ return __atomic_load_n(&off,__ATOMIC_ACQUIRE); }
// waits until it changes
J int Java_moe_n4tsu_ash_Main_brightness(void*,void*){ u64 o; read(LF,&o,8); return __atomic_load_n(&lit_n,__ATOMIC_ACQUIRE); }
// HarmonyOS has ended: nobody will ask for its buffers again
J void Java_moe_n4tsu_ash_Main_forget(void*,void*){ VibMsg stop; memset(&stop,0,sizeof stop); stop.op=VIB_STOP; vib_push(stop); SenCmd rst={SEN_RESET,0,0,0}; sen_cmd_push(rst); let_go(__atomic_exchange_n(&slept,(Held*)nullptr,__ATOMIC_ACQ_REL)); sl.lock(); now_n=0; __atomic_store_n(&ltpo_active,0,__ATOMIC_RELEASE); sl.unlock(); adpf.l.lock(); adpf_close_locked(); adpf.last_frame_ns=0; adpf.l.unlock(); bl.lock(); int n=0; for(auto&h:bufs)for(Buf**p=&h;*p;){ Buf*b=*p; b->dead=true; if(b->pins>0){ p=&b->next; continue; } *p=b->next; nbuf--; n++; AHardwareBuffer_release(b->b); delete b; } bl.unlock(); __atomic_store_n(&off,0,__ATOMIC_RELEASE); __atomic_store_n(&vsync_wanted,1,__ATOMIC_RELEASE); lit(-1); frames=0; LOG("%d buffers of the last run let go, %u still shown",n,nbuf); }
J void Java_moe_n4tsu_ash_Main_senCatalog(void**env,void*,void*types,void*ranges,void*res,void*powers,void*minUs,void*maxUs,int count){
  if(count<0)count=0; if(count>SEN_MAX)count=SEN_MAX;
  int ty[SEN_MAX],mn[SEN_MAX],mx[SEN_MAX]; float rg[SEN_MAX],rs[SEN_MAX],pw[SEN_MAX];
  auto gi=(void(*)(void*,void*,int,int,int*))((void**)*env)[203];
  auto gf=(void(*)(void*,void*,int,int,float*))((void**)*env)[205];
  if(count>0){ gi(env,types,0,count,ty); gf(env,ranges,0,count,rg); gf(env,res,0,count,rs); gf(env,powers,0,count,pw); gi(env,minUs,0,count,mn); gi(env,maxUs,0,count,mx); }
  sen_sl.lock(); sen_ncat=count; for(int i=0;i<count;i++)sen_cat[i]={ty[i],rg[i],rs[i],pw[i],mn[i],mx[i]}; sen_sl.unlock();
  LOG("sensor catalog: %d sensors",count); }
J int Java_moe_n4tsu_ash_Main_senNext(void**env,void*,void*out){
  SenCmd q; for(;;){ u32 cur=__atomic_load_n(&sen_seq,__ATOMIC_ACQUIRE); sen_ql.lock(); if(sen_qh!=sen_qt){ q=sen_q[sen_qt++&31]; sen_ql.unlock(); break; } sen_ql.unlock(); syscall(98,&sen_seq,128,cur,nullptr,nullptr,0); }
  int b[3]={(int)q.op,q.type,q.period_us}; ((void(*)(void*,void*,int,int,const int*))((void**)*env)[211])(env,out,0,3,b); return 3; }
J void Java_moe_n4tsu_ash_Main_senEvent(void*,void*,int type,long ts,int acc,float v0,float v1,float v2,float v3,int count){
  if(count<1||count>4)return;
  SenEv e; memset(&e,0,sizeof e); e.type=type; e.accuracy=acc; e.timestamp=ts; e.count=(u32)count; e.v[0]=v0; e.v[1]=v1; e.v[2]=v2; e.v[3]=v3;
  iovec v={&e,sizeof e}; msghdr h; memset(&h,0,sizeof h); h.iov=&v; h.iovlen=1;
  // 在 sen_sl 锁内完成非阻塞发送，防止解锁后 sen_serve/serve 关闭 sen_fd 并复用 fd 号；EAGAIN 满或断连按原语义丢弃本次
  sen_sl.lock(); if(sen_fd>=0)sendmsg(sen_fd,&h,MSG_NOSIGNAL|MSG_DONTWAIT); sen_sl.unlock(); }
// ABI 与 Main.java 一致：每次从环形队列按序取出一个 VibMsg，写入 [op,duration,amplitude,effect,cnt,durations...,amplitudes...]，返回长度 5+2*cnt（cap 不足或 out 为空返回 0）
J int Java_moe_n4tsu_ash_Main_vibNext(void**env,void*,void*out,int cap){ VibMsg q; for(;;){ u32 cur=__atomic_load_n(&vib_seq,__ATOMIC_ACQUIRE); vl.lock(); if(vib_qt!=vib_qh){ q=vib_q[vib_qt++&15]; vl.unlock(); break; } vl.unlock(); syscall(98,&vib_seq,128,cur,nullptr,nullptr,0); } u32 cnt=q.count>VIB_MAX_STEPS?VIB_MAX_STEPS:q.count; int len=5+(int)cnt*2; if(cap<len||!out)return 0; int b[5+VIB_MAX_STEPS*2]; b[0]=(int)q.op; b[1]=(int)q.duration; b[2]=q.amplitude; b[3]=q.effect; b[4]=(int)cnt; for(u32 i=0;i<cnt;i++){ b[5+i]=(int)q.durations[i]; b[5+cnt+i]=(int)q.amplitudes[i]; } ((void(*)(void*,void*,int,int,const int*))((void**)*env)[211])(env,out,0,len,b); return len; }
J long Java_moe_n4tsu_ash_Main_hold(void*,void*,unsigned char asleep){ return (long)(asleep?__atomic_exchange_n(&slept,(Held*)nullptr,__ATOMIC_ACQ_REL):hold()); }
J void Java_moe_n4tsu_ash_Main_shot(void**env,void*,long held,void*to,int w,int h){ Held*q=(Held*)held; size_t n=(size_t)w*(size_t)h*4; u32*o=(u32*)operator new(n); for(size_t i=0;i<n/4;i++)o[i]=0xff000000; paint(q,o,w,h); let_go(q); ((void(*)(void*,void*,int,int,const int*))((void**)*env)[211])(env,to,0,w*h,(const int*)o); operator delete(o); } // 211: SetIntArrayRegion
J void Java_moe_n4tsu_ash_Main_unseen(void*,void*,bool on){ __atomic_store_n(&unseen,on,__ATOMIC_RELEASE); if(on)beat_wake(); }
J void Java_moe_n4tsu_ash_Main_tune(void*,void*,int mode,int cap,int therm,int steady){
  if(mode<0||mode>2)mode=0;
  if(cap<0||cap>240)cap=0;
  if(therm<0||therm>2)therm=0;
  __atomic_store_n(&perf_mode,mode,__ATOMIC_RELAXED);
  __atomic_store_n(&cap_hz,cap,__ATOMIC_RELAXED);
  __atomic_store_n(&thermal_lvl,therm,__ATOMIC_RELAXED);
  __atomic_store_n(&steady_mode,steady?1:0,__ATOMIC_RELAXED);
  if(mode==2){ adpf.l.lock(); adpf_close_locked(); adpf.l.unlock(); }
  sl.lock();
  if(visible&&root&&(__atomic_load_n(&ltpo_active,__ATOMIC_ACQUIRE)||steady)){
    float hz=(float)eff_hz();
    Tx*t=ASurfaceTransaction_create();
    for(int i=0;i<D_MAXL;i++)if(shown[i]&&sc[i])set_sc_rate(t,sc[i],hz,true);
    ASurfaceTransaction_apply(t); ASurfaceTransaction_delete(t);
    if(steady)__atomic_store_n(&ltpo_active,1,__ATOMIC_RELEASE);
  }
  sl.unlock();
}
J void Java_moe_n4tsu_ash_Main_hintThreads(void**env,void*,void*arr){
  if(!arr)return;
  int len=((int(*)(void*,void*))((void**)*env)[171])(env,arr); // GetArrayLength
  if(len<=0)return;
  if(len>16)len=16;
  int tmp[16];
  ((void(*)(void*,void*,int,int,int*))((void**)*env)[203])(env,arr,0,len,tmp); // GetIntArrayRegion
  adpf.l.lock();
  if(!adpf.inited)adpf_init();
  bool same=len==adpf.ntids&&!memcmp(tmp,adpf.tids,(size_t)len*sizeof(int));
  if(!same){
    memcpy(adpf.tids,tmp,(size_t)len*sizeof(int));
    adpf.ntids=len;
    if(adpf.ok&&__atomic_load_n(&perf_mode,__ATOMIC_RELAXED)!=2&&__atomic_load_n(&visible,__ATOMIC_ACQUIRE)&&!__atomic_load_n(&off,__ATOMIC_ACQUIRE)){
      long tgt=adpf.target_ns?adpf.target_ns:(long)(__atomic_load_n(&beat_len,__ATOMIC_RELAXED)*94/100);
      if(tgt<4500000)tgt=4500000;
      adpf_sync_threads_locked(tgt);
    }
  }
  adpf.l.unlock();
}
J long Java_moe_n4tsu_ash_Main_frames(void*,void*){ return (long)frames; }
J long Java_moe_n4tsu_ash_Main_pulse(void*,void*){ return (long)__atomic_load_n(&pulse,__ATOMIC_RELAXED); }
// 统一原生 GPU 能力探测（与 drivers/vulkan/icd.cc 及 drivers/kbase.h 对齐）：
// bit 0 = Adreno (/dev/kgsl-3d0), bit 1 = Mali CSF (ioctl 52), bit 2 = Mali JM uAPI v11 (ioctl 0 major==11，麒麟 990 / 9000 / 9000E)
J int Java_moe_n4tsu_ash_Limits_probeGpu(void*,void*){
  int flags=0;
  int kg=open("/dev/kgsl-3d0",2|02000000);
  if(kg>=0){ close(kg); flags|=1; }
  int ml=open("/dev/mali0",2|02000000);
  if(ml>=0){
    struct { unsigned short major,minor; } v={0,0};
    // _IOWR(0x80, 52, 4) = 0xC0048034 (CSF)
    if(!ioctl(ml,(int)0xC0048034U,&v))flags|=2;
    else {
      v={0,0};
      // _IOWR(0x80, 0, 4) = 0xC0048000 (JM uAPI v11)
      if(!ioctl(ml,(int)0xC0048000U,&v)&&v.major==11)flags|=4;
    }
    close(ml);
  }
  return flags;
}
J void Java_moe_n4tsu_ash_Main_rate(void*,void*,int hz){
  if(hz<30||hz>240)return;
  sl.lock();
  if(hz>HZ)HZ=hz;
  if(pace>=60||pace==0)pace=hz;
  if(visible&&root&&__atomic_load_n(&ltpo_active,__ATOMIC_ACQUIRE)){
    float eh=(float)eff_hz();
    Tx*t=ASurfaceTransaction_create();
    for(int i=0;i<D_MAXL;i++)if(shown[i]&&sc[i])set_sc_rate(t,sc[i],eh,true);
    ASurfaceTransaction_apply(t); ASurfaceTransaction_delete(t);
  }
  sl.unlock();
}
J void Java_moe_n4tsu_ash_Main_surface(void*env,void*,void*surface,int w,int h,int hz,int dpi,int panelW,int panelH,int rotation){
  sl.lock();
  Win*n=(surface&&w>0&&h>0&&panelW>0&&panelH>0)?ANativeWindow_fromSurface(env,surface):nullptr;
  if(n&&n==cur_win&&root){
    ANativeWindow_release(n);
    if(!W){ W=panelW; H=panelH; HZ=hz; DPI=dpi; } else if(hz>HZ)HZ=hz;
    viewport.fit(W,H,w,h,rotation); pace=hz;
    __atomic_store_n(&visible,true,__ATOMIC_RELEASE);
    refit();
    LOG("surface refit %dx%d %d Hz, panel %dx%d rotation %d",w,h,hz,W,H,rotation);
    sl.unlock(); __atomic_store_n(&vsync_wanted,1u,__ATOMIC_RELEASE); beat_wake(); return;
  }
  __atomic_store_n(&visible,false,__ATOMIC_RELEASE);
  __atomic_store_n(&ltpo_active,0,__ATOMIC_RELEASE);
  if(root){ Tx*t=ASurfaceTransaction_create(); ASurfaceTransaction_reparent(t,root,nullptr); ASurfaceTransaction_apply(t); ASurfaceTransaction_delete(t);
    for(int i=0;i<D_MAXL;i++){ if(sc[i])ASurfaceControl_release(sc[i]); sc[i]=nullptr; if(onsc[i])buf_drop(onsc[i],1,false); onsc[i]=0; shown[i]=false; over[i]=0; }
    ASurfaceControl_release(root); root=nullptr;
  }
  if(cur_win){ ANativeWindow_release(cur_win); cur_win=nullptr; }
  if(n){
    root=ASurfaceControl_createFromWindow(n,"msh");
    if(root)for(auto&s:sc)s=ASurfaceControl_create(root,"msh layer");
    if(root)cur_win=n; else ANativeWindow_release(n);
    if(!W){ W=panelW; H=panelH; HZ=hz; DPI=dpi; } else if(hz>HZ)HZ=hz;
    viewport.fit(W,H,w,h,rotation); pace=hz;
    __atomic_store_n(&visible,root!=nullptr,__ATOMIC_RELEASE);
    if(root&&now_n)again();
    LOG("surface %dx%d %d Hz, panel %dx%d rotation %d",w,h,hz,W,H,rotation);
  }
  sl.unlock();
  if(!__atomic_load_n(&visible,__ATOMIC_ACQUIRE)){ adpf.l.lock(); adpf_close_locked(); adpf.l.unlock(); }
  else { __atomic_store_n(&vsync_wanted,1u,__ATOMIC_RELEASE); beat_wake(); }
}
