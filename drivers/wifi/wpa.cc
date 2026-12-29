// libwpa.z.so, the part of HarmonyOS that logs in to a Wi-Fi network (wpa_supplicant's place). Android did that already: joining the network Android is on succeeds, any other fails.
// The password that HarmonyOS passes along is neither checked nor kept: this program has no radio to try it on, and Android does not tell its own.
#include "air.h"
#include <sys/socket.h>
#include <sys/un.h>
#include <sys/ioctl.h>
#include <poll.h>
#include <stdarg.h>
extern "C" void WpaEventReport(const char*ifname,uint32_t event,void*data);
#define PUB extern "C" __attribute__((visibility("default")))
enum{ DISCONNECT=0,CONNECT=1,STATE=3,REJECT=5 }; enum{ OFF=0,INACTIVE=2,SCANNING=3,ASSOCIATING=5,ASSOCIATED=6,HANDSHAKE=7,COMPLETED=9 };
struct Net{ bool used,enabled; char ssid[33],key[24]; }; static Net net[64]; static int want=-1,cur=-1,sock=-1; static bool have,stop; static Air now; static const char IF[]="wlan0";
static pthread_mutex_t mu=PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t cv=PTHREAD_COND_INITIALIZER;
static void carrier(bool on){ int s=socket(AF_INET,SOCK_DGRAM|SOCK_CLOEXEC,0); struct{ char n[16]; int v; char pad[20]; } r={}; memcpy(r.n,IF,6); r.v=on; ioctl(s,0x89f0,&r); close(s); } // runtime/net.cc: the interface has a link
static void state(int st,int id,const Air&a){ struct{ int st; uint8_t bssid[6]; int id; uint8_t ssid[132]; } e={}; e.st=st; e.id=id; memcpy(e.bssid,a.bssid,6); strcpy((char*)e.ssid,a.ssid); WpaEventReport(IF,STATE,&e); }
static void lost(int reason,bool own){ if(cur<0)return; struct{ uint8_t bssid[6]; int why,own; } e={}; memcpy(e.bssid,now.bssid,6); e.why=reason; e.own=own; int id=cur; cur=-1; carrier(false); WpaEventReport(IF,DISCONNECT,&e); state(OFF,id,now); }
static void join(int id){ Air a=air(); if(!a.on||strcmp(a.ssid,net[id].ssid)){ struct{ uint8_t bssid[6]; int code,timeout; } e={}; e.code=1; e.timeout=1; Air x={}; strcpy(x.ssid,net[id].ssid); state(ASSOCIATING,id,x); WpaEventReport(IF,REJECT,&e); state(OFF,id,x); return; }
  now=a; state(ASSOCIATING,id,a); usleep(20000); state(ASSOCIATED,id,a); state(HANDSHAKE,id,a); carrier(true); cur=id; state(COMPLETED,id,a); struct{ uint8_t bssid[6]; int id; } e={}; memcpy(e.bssid,a.bssid,6); e.id=id; WpaEventReport(IF,CONNECT,&e); }
/// Does what was asked for and follows Android: events are sent from here, never from inside a command.
static void*follow(void*){
  for(;;){
    pthread_mutex_lock(&mu);
    if(!stop&&want==-1){
      if(cur<0)pthread_cond_wait(&cv,&mu);
      else {
        struct timespec ts; clock_gettime(CLOCK_REALTIME,&ts); ts.tv_sec+=3;
        pthread_cond_timedwait(&cv,&mu,&ts);
      }
    }
    bool done=stop; int w=want; want=-1;
    pthread_mutex_unlock(&mu);
    if(done)break;
    if(w==-2)lost(3,true);
    else if(w>=0){ if(cur>=0&&cur!=w)lost(3,true); if(cur!=w)join(w); }
    if(cur>=0){
      Air a=air();
      if(!a.on||strcmp(a.ssid,now.ssid))lost(3,false);
      else {
        if(memcmp(a.bssid,now.bssid,6)){ struct{ uint8_t b[6]; char why[32]; } e={}; memcpy(e.b,a.bssid,6); strcpy(e.why,"ASSOC_COMPLETE"); WpaEventReport(IF,2,&e); }
        now=a;
      }
    }
  }
  return 0;
}
static void ask(int w){ pthread_mutex_lock(&mu); want=w; pthread_cond_signal(&cv); pthread_mutex_unlock(&mu); }
static const char*lock(int s){ return s==0?"NONE":s==4?"SAE":s==3?"WPA2/IEEE 802.1X/EAP":s==6?"OWE":"WPA2-PSK"; }
static bool is(const char*&c,const char*w){ size_t n=strlen(w); if(strncmp(c,w,n)||(c[n]&&c[n]!=' '))return false; c+=n; while(*c==' ')c++; return true; }
static int id_of(const char*c){ int i=atoi(c); return i>=0&&i<64&&net[i].used?i:-1; }
static void unquote(char*o,size_t n,const char*v){ size_t l=strlen(v); if(l>=2&&*v=='"'&&v[l-1]=='"'){ v++; l-=2; if(l>=n)l=n-1; memcpy(o,v,l); o[l]=0; return; } size_t k=0; for(;k+1<n&&v[2*k]&&v[2*k+1];k++){ unsigned x; if(sscanf(v+2*k,"%2x",&x)!=1)break; o[k]=(char)x; } o[k]=0; }
static int answer(const char*c,char*o,size_t n){ Air a=now; if(!strncmp(c,"IFNAME=",7)){ if(strncmp(c+7,"wlan0 ",6))return snprintf(o,n,"FAIL\n"); c+=13; }
  if(is(c,"PING"))return snprintf(o,n,"PONG\n"); if(is(c,"TERMINATE")){ pthread_mutex_lock(&mu); stop=true; pthread_cond_signal(&cv); pthread_mutex_unlock(&mu); return snprintf(o,n,"OK\n"); }
  if(is(c,"INTERFACE_ADD")){ have=true; return snprintf(o,n,"OK\n"); } if(is(c,"INTERFACE_REMOVE")){ ask(-2); have=false; return snprintf(o,n,"OK\n"); }
  if(is(c,"STATUS")){ if(cur<0)return snprintf(o,n,"wpa_state=DISCONNECTED\naddress=02:6d:73:68:00:02\n"); return snprintf(o,n,"bssid=%02x:%02x:%02x:%02x:%02x:%02x\nfreq=%d\nssid=%s\nid=%d\nmode=station\npairwise_cipher=CCMP\ngroup_cipher=CCMP\nkey_mgmt=%s\nwpa_state=COMPLETED\naddress=02:6d:73:68:00:02\n",a.bssid[0],a.bssid[1],a.bssid[2],a.bssid[3],a.bssid[4],a.bssid[5],a.freq,a.ssid,cur,lock(a.sec)); }
  if(is(c,"SIGNAL_POLL")){ a=air(); return snprintf(o,n,"RSSI=%d\nLINKSPEED=%d\nNOISE=-95\nFREQUENCY=%d\nWIDTH=80 MHz\n",a.rssi,a.speed,a.freq); }
  if(is(c,"ADD_NETWORK")){ for(int i=0;i<64;i++)if(!net[i].used){ net[i]={}; net[i].used=true; return snprintf(o,n,"%d\n",i); } return snprintf(o,n,"FAIL\n"); }
  if(is(c,"SET_NETWORK")){ int i=id_of(c); if(i<0)return snprintf(o,n,"FAIL\n"); if((c=strchr(c,' '))){ while(*c==' ')c++; if(is(c,"ssid"))unquote(net[i].ssid,33,c); else if(is(c,"key_mgmt")){ strncpy(net[i].key,c,23); net[i].key[23]=0; } } return snprintf(o,n,"OK\n"); }
  if(is(c,"GET_NETWORK")){ int i=id_of(c); if(i<0||!(c=strchr(c,' ')))return snprintf(o,n,"FAIL\n"); while(*c==' ')c++; if(is(c,"ssid"))return snprintf(o,n,"\"%s\"",net[i].ssid); if(is(c,"key_mgmt"))return snprintf(o,n,"%s",net[i].key[0]?net[i].key:"NONE"); return snprintf(o,n,"*"); }
  if(is(c,"LIST_NETWORKS")){ int k=snprintf(o,n,"network id / ssid / bssid / flags\n"); for(int i=0;i<64&&k<(int)n-80;i++)if(net[i].used)k+=snprintf(o+k,n-k,"%d\t%s\tany\t%s\n",i,net[i].ssid,i==cur?"[CURRENT]":net[i].enabled?"":"[DISABLED]"); return k; }
  if(is(c,"SELECT_NETWORK")||is(c,"ENABLE_NETWORK")){ int i=id_of(c); if(i<0)return snprintf(o,n,"FAIL\n"); net[i].enabled=true; ask(i); return snprintf(o,n,"OK\n"); }
  bool gone=is(c,"REMOVE_NETWORK"); if(gone||is(c,"DISABLE_NETWORK")){ bool all=!strncmp(c,"all",3); int i=all?-1:id_of(c); for(int k=0;k<64;k++)if(all||k==i){ if(k==cur)ask(-2); net[k].enabled=false; if(gone)net[k].used=false; } return snprintf(o,n,"OK\n"); }
  if(is(c,"DISCONNECT")){ ask(-2); return snprintf(o,n,"OK\n"); }
  if(is(c,"RECONNECT")||is(c,"REASSOCIATE")){ if(cur<0)for(int i=0;i<64;i++)if(net[i].used&&net[i].enabled){ ask(i); break; } return snprintf(o,n,"OK\n"); }
  if(is(c,"SCAN_RESULTS")){ a=air(); int k=snprintf(o,n,"bssid / frequency / signal level / flags / ssid\n"); if(a.on)k+=snprintf(o+k,n-k,"%02x:%02x:%02x:%02x:%02x:%02x\t%d\t%d\t[%s][ESS]\t%s\n",a.bssid[0],a.bssid[1],a.bssid[2],a.bssid[3],a.bssid[4],a.bssid[5],a.freq,a.rssi,a.sec==0?"ESS":a.sec==4?"WPA2-SAE-CCMP":"WPA2-PSK-CCMP",a.ssid); return k; }
  if(is(c,"GET"))return is(c,"country")?snprintf(o,n,"CN"):snprintf(o,n,"FAIL\n"); if(is(c,"GET_CONNECTION_CAPABILITY"))return snprintf(o,n,"\n"); if(is(c,"GET_REQUIRE_PMF"))return snprintf(o,n,"%d\n",a.sec==4||a.sec==6);
  if(!strncmp(c,"P2P_",4)||!strncmp(c,"WPS_",4)||!strncmp(c,"GET_",4))return snprintf(o,n,"FAIL\n"); return snprintf(o,n,"OK\n"); }
PUB int wpa_main(int argc,char**argv){ const char*path="/data/service/el1/public/wifi/sockets/wpa/wlan0"; for(int i=0;i<argc;i++)if(argv[i]&&!strncmp(argv[i],"-g@abstract:",12))path=argv[i]+12; // as the service starts it
  stop=false; cur=want=-1; memset(net,0,sizeof net); sockaddr_un u={}; u.sun_family=AF_UNIX; strncpy(u.sun_path+1,path,sizeof u.sun_path-2); /* the caller names it in full length */ sock=socket(AF_UNIX,SOCK_DGRAM|SOCK_CLOEXEC,0); if(bind(sock,(sockaddr*)&u,sizeof u)){ LOG("the login part cannot listen"); close(sock); return -1; }
  pthread_t t; pthread_create(&t,0,follow,0); LOG("the pretended Wi-Fi login is ready"); static char in[4096],out[8192];
  while(!stop){ sockaddr_un f; socklen_t l=sizeof f; ssize_t n=recvfrom(sock,in,sizeof in-1,0,(sockaddr*)&f,&l); if(n<0)continue; in[n]=0; int k=answer(in,out,sizeof out); if(k<0)k=0; if(k>(int)sizeof out)k=sizeof out; sendto(sock,out,k,0,(sockaddr*)&f,l); }
  pthread_join(t,0); lost(3,true); close(sock); sock=-1; return 0; }
// the same library is also the hotspot's place: there is none
PUB int ap_main(int,char**){ return -1; } PUB void*getHostapd(){ return 0; }
