// libwifi_hal_hw.z.so, the Wi-Fi chip as HarmonyOS' chip service sees it: one chip with "wlan0" that hears exactly one network, the one Android is connected to.
#include "air.h"
extern "C" void*_Znwm(size_t); extern "C" void _ZdlPv(void*);
template<class T>struct Vec{ T*b,*e,*c; void set(const T*p,size_t n){ if(b)_ZdlPv(b); b=e=c=0; if(!n)return; b=(T*)_Znwm(n*sizeof(T)); memcpy((void*)b,p,n*sizeof(T)); e=c=b+n; } }; // std::vector as HarmonyOS' libc++ lays it out
struct Result{ uint32_t flags; Vec<uint8_t> bssid; uint16_t caps; uint32_t freq; uint16_t interval; int qual,level; uint32_t age; uint64_t tsf; Vec<uint8_t> variable,ie,beacon; }; static_assert(sizeof(Result)==136);
struct Signal{ int rssi,freq,tx,rx,noise,snr,load,delay; uint64_t txb,rxb; int fail,txp,rxp; uint16_t self; int c0,c1; Vec<uint8_t> ext; };
typedef void(*Done)(void*); struct Hear{ void(*scan)(int); void(*rssi)(int,int,int); void(*msg)(uint32_t,const void*); };
static pthread_mutex_t mu=PTHREAD_MUTEX_INITIALIZER; static pthread_cond_t cv=PTHREAD_COND_INITIALIZER; static bool leaving; static Done done; static Hear hear; static int chip,wlan; static void*wlans[1]={&wlan};
enum{ OK=0,NO=-3 };
static int init(void**h){ pthread_mutex_lock(&mu); leaving=false; pthread_mutex_unlock(&mu); *h=&chip; return OK; }
static int ready(){ return OK; }
static void leave(void*,Done d){ pthread_mutex_lock(&mu); done=d; leaving=true; pthread_cond_broadcast(&cv); pthread_mutex_unlock(&mu); }
static void loop(void*h){ pthread_mutex_lock(&mu); while(!leaving)pthread_cond_wait(&cv,&mu); Done d=done; done=0; hear={}; pthread_mutex_unlock(&mu); if(d)d(h); }
static uint32_t features(const char*){ return 0x3; } // a station, also on 5 GHz
static int chipset(void*,uint64_t*s){ *s=0x3; return OK; }
static int ifaces(void*,int*n,void***l){ *n=1; *l=wlans; return OK; }
static int ifname(void*,char*n,size_t l){ if(l<6)return -5; memcpy(n,"wlan0",6); return OK; }
static int channels(void*,int band,Vec<uint32_t>&v){ uint32_t f[64]; int n=0; if(band&1)for(int i=2412;i<=2472;i+=5)f[n++]=i; if(band&2){ for(int i=5180;i<=5240;i+=20)f[n++]=i; for(int i=5745;i<=5825;i+=20)f[n++]=i; } if(band&4){ for(int i=5260;i<=5320;i+=20)f[n++]=i; for(int i=5500;i<=5720;i+=20)f[n++]=i; } if(band&~7&&n<30)for(int i=5955;i<=6415;i+=20)f[n++]=i; v.set(f,n); return OK; }
static int create(void*,const char*n,int type){ return type==0&&!strcmp(n,"wlan0")?OK:NO; }
static int drop(void*,const char*){ return OK; }
static int restart(void*,void*){ return OK; }
static uint32_t caps(const char*){ return 0x3; }
static int country(void*,const char*){ return OK; }
static int coex(bool&b){ b=false; return OK; }
static void*heard(void*kind){ usleep(120000); pthread_mutex_lock(&mu); auto f=hear.scan; pthread_mutex_unlock(&mu); if(f)f((int)(long)kind); return 0; }
static int look(long kind){ pthread_t t; if(pthread_create(&t,0,heard,(void*)kind))return -1; pthread_detach(t); return OK; } static int scan(void*,const void*){ return look(34); } static int watch(void*,const void*){ return air().on?look(77):OK; } // nl80211's numbers: new results of a scan, of the scan that goes on by itself while the screen is off
static int fine(void*){ return OK; }
/// 构造符合 802.11 规范的信标 IE：补充 2.4/5/6 GHz 信道信息及 RSN / HT / VHT / HE / EHT 能力字段。
static size_t beacon(const Air&a,uint8_t*o){ uint8_t*w=o; auto el=[&](uint8_t id,const uint8_t*p,size_t n){ *w++=id; *w++=(uint8_t)n; memcpy(w,p,n); w+=n; }; auto zero=[&](uint8_t id,size_t n,int ext=-1){ uint8_t z[64]={}; if(ext>=0)z[0]=(uint8_t)ext; el(id,z,n); };
  el(0,(const uint8_t*)a.ssid,strlen(a.ssid)); static const uint8_t r[]={0x8c,0x12,0x98,0x24,0xb0,0x48,0x60,0x6c}; el(1,r,8);
  if(a.freq<2500){ uint8_t c=(uint8_t)((a.freq-2407)/5); el(3,&c,1); }
  else if(a.freq>=5180&&a.freq<=5885){
    // 5 GHz：附加 HT Operation（tag 61）填入主信道，便于部分协议栈准确显示频段与信道
    uint8_t c=(uint8_t)((a.freq-5000)/5);
    uint8_t htop[22]={}; htop[0]=c;
    if(a.std>=4){ zero(45,26); el(61,htop,22); }
    else { uint8_t reg[3]={115,c,0}; el(59,reg,3); }
  } else if(a.freq>=5955&&a.freq<=7115){
    uint8_t c=(uint8_t)((a.freq-5950)/5);
    uint8_t reg[3]={131,c,0}; el(59,reg,3);
  }
  int akm=a.sec==2||a.sec==11?2:a.sec==4?8:a.sec==3||a.sec==5||a.sec==9?1:a.sec==6?18:0; // open, WEP, PSK, EAP, SAE, WPA3 enterprise, OWE as Android numbers them
  if(akm){ uint8_t s[]={1,0, 0,0x0f,0xac,4, 1,0, 0,0x0f,0xac,4, 1,0, 0,0x0f,0xac,(uint8_t)akm, (uint8_t)(akm==8||akm==18||a.sec==5||a.sec==9?0xc0:0),0}; el(48,s,sizeof s); }
  if(a.std>=4&&a.freq<2500){ zero(45,26); zero(61,22); }
  if(a.std>=5&&a.freq>5000&&a.freq<5945){ zero(191,12); zero(192,5); }
  if(a.std>=6){ zero(255,22,35); zero(255,7,36); }
  if(a.std>=8){ zero(255,16,108); zero(255,6,106); }
  return w-o; }
static int results(void*,Vec<Result>&v){
  Air list[33]; int n=0;
  Air cur=air();
  if(cur.on)list[n++]=cur;
  Air extra[32]; int m=air_scan(extra,32);
  for(int i=0;i<m&&n<33;i++){
    if(cur.on&&!strcmp(extra[i].ssid,cur.ssid))continue;
    list[n++]=extra[i];
  }
  if(!n){ v.set(0,0); return OK; }
  Result rs[33]; memset(rs,0,sizeof(Result)*n);
  timespec t; clock_gettime(CLOCK_BOOTTIME,&t);
  uint64_t tsf=(uint64_t)t.tv_sec*1000000+t.tv_nsec/1000;
  for(int i=0;i<n;i++){
    uint8_t ie[448]; size_t ieLen=beacon(list[i],ie);
    rs[i].bssid.set(list[i].bssid,6);
    rs[i].caps=list[i].sec?0x11:1;
    rs[i].freq=list[i].freq;
    rs[i].interval=100;
    rs[i].level=list[i].rssi;
    rs[i].tsf=tsf;
    rs[i].ie.set(ie,ieLen);
  }
  if(v.b)v.e=v.b;
  v.set(rs,(size_t)n);
  return OK; }
static int power(const char*,int){ return OK; } static int getpower(const char*,int*m){ *m=0; return OK; }
static int signal(void*,Signal&s){ Air a=air(); if(!a.on)return -4; s.rssi=s.c0=s.c1=a.rssi; s.freq=a.freq; s.tx=s.rx=a.speed*10; s.noise=-95; s.snr=a.rssi+95; s.load=0;
  if(FILE*f=fopen("/dev/msh/traffic","re")){ int i; long long rp,rb,tp,tb; while(fscanf(f,"%d %lld %lld %lld %lld",&i,&rp,&rb,&tp,&tb)==5)if(i==3){ s.rxp=(int)(rp&0x7fffffff); s.txp=(int)(tp&0x7fffffff); s.rxb=(uint64_t)rb; s.txb=(uint64_t)tb; } fclose(f); } return OK; } // what came and went makes the small arrows beside the Wi-Fi sign
static int rule(int,int,int){ return OK; }
static int listen(const char*,Hear h){ pthread_mutex_lock(&mu); hear=h; pthread_mutex_unlock(&mu); return OK; }
extern "C" __attribute__((visibility("default"))) int InitWifiVendorHalFuncTable(void**t){ if(!t)return -1; void*f[]={(void*)init,(void*)ready,(void*)leave,(void*)loop,(void*)features,(void*)chipset,(void*)ifaces,(void*)ifname,(void*)channels,(void*)create,(void*)drop,(void*)restart,(void*)caps,(void*)ready,(void*)fine,(void*)country,(void*)getpower,(void*)power,(void*)coex,(void*)scan,(void*)watch,(void*)fine,(void*)results,(void*)power,(void*)signal,(void*)rule,(void*)listen,(void*)power}; for(size_t i=0;i<sizeof f/8;i++)t[i]=f[i]; LOG("the pretended Wi-Fi chip is ready"); return OK; } // the rest of the table keeps the service's own "not supported"
