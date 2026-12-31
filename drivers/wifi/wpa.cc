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
struct Net{ bool used,enabled; char ssid[33],key[64]; }; static Net net[64]; static int want=-1,cur=-1,sock=-1; static bool have,stop; static Air now; static const char IF[]="wlan0";
static pthread_mutex_t mu=PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t cv=PTHREAD_COND_INITIALIZER;
static void carrier(bool on){ int s=socket(AF_INET,SOCK_DGRAM|SOCK_CLOEXEC,0); struct{ char n[16]; int v; char pad[20]; } r={}; memcpy(r.n,IF,6); r.v=on; ioctl(s,0x89f0,&r); close(s); } // runtime/net.cc: the interface has a link
static void state(int st,int id,const Air&a){ struct{ int st; uint8_t bssid[6]; int id; uint8_t ssid[132]; } e={}; e.st=st; e.id=id; memcpy(e.bssid,a.bssid,6); strcpy((char*)e.ssid,a.ssid); WpaEventReport(IF,STATE,&e); }
static void lost(int reason,bool own){
  pthread_mutex_lock(&mu);
  if(cur<0){ pthread_mutex_unlock(&mu); return; }
  Air snap=now; int id=cur; cur=-1;
  pthread_mutex_unlock(&mu);
  struct{ uint8_t bssid[6]; int why,own; } e={}; memcpy(e.bssid,snap.bssid,6); e.why=reason; e.own=own;
  carrier(false); WpaEventReport(IF,DISCONNECT,&e); state(OFF,id,snap);
}
static void join(int id){
  char target[33]={};
  pthread_mutex_lock(&mu);
  if(id>=0&&id<64&&net[id].used)strncpy(target,net[id].ssid,32);
  pthread_mutex_unlock(&mu);
  Air a=air();
  if(!target[0]||!a.on||strcmp(a.ssid,target)){
    struct{ uint8_t bssid[6]; int code,timeout; } e={}; e.code=1; e.timeout=1;
    Air x={}; strncpy(x.ssid,target,32);
    state(ASSOCIATING,id,x); WpaEventReport(IF,REJECT,&e); state(OFF,id,x); return;
  }
  pthread_mutex_lock(&mu); now=a; pthread_mutex_unlock(&mu);
  state(ASSOCIATING,id,a); usleep(20000); state(ASSOCIATED,id,a); state(HANDSHAKE,id,a); carrier(true);
  pthread_mutex_lock(&mu); cur=id; pthread_mutex_unlock(&mu);
  state(COMPLETED,id,a);
  struct{ uint8_t bssid[6]; int id; } e={}; memcpy(e.bssid,a.bssid,6); e.id=id; WpaEventReport(IF,CONNECT,&e);
}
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
    bool done=stop; int w=want; want=-1; int cur_id=cur; Air snap=now;
    pthread_mutex_unlock(&mu);
    if(done)break;
    if(w==-2){ lost(3,true); cur_id=-1; }
    else if(w>=0){ if(cur_id>=0&&cur_id!=w)lost(3,true); if(cur_id!=w){ join(w); pthread_mutex_lock(&mu); cur_id=cur; snap=now; pthread_mutex_unlock(&mu); } }
    if(cur_id>=0){
      Air a=air();
      if(!a.on||strcmp(a.ssid,snap.ssid))lost(3,false);
      else {
        bool roamed=memcmp(a.bssid,snap.bssid,6)!=0;
        pthread_mutex_lock(&mu); now=a; pthread_mutex_unlock(&mu);
        if(roamed){ struct{ uint8_t b[6]; char why[32]; } e={}; memcpy(e.b,a.bssid,6); strcpy(e.why,"ASSOC_COMPLETE"); WpaEventReport(IF,2,&e); }
      }
    }
  }
  return 0;
}
static void ask(int w){ pthread_mutex_lock(&mu); want=w; pthread_cond_signal(&cv); pthread_mutex_unlock(&mu); }
static const char*lock(int s){
  switch(s){
    case 0: return "NONE";
    case 1: return "WEP";
    case 3: return "WPA-EAP";
    case 4: return "SAE";
    case 5: return "WPA3-EAP";
    case 6: return "OWE";
    case 9: return "WPA3-EAP-192";
    default: return "WPA2-PSK";
  }
}
static const char*scan_flags(int s){
  switch(s){
    case 0: return "ESS";
    case 1: return "WEP";
    case 3: return "WPA2-EAP-CCMP";
    case 4: return "WPA3-SAE-CCMP";
    case 5: return "WPA3-EAP-CCMP";
    case 6: return "OWE-CCMP";
    case 9: return "WPA3-EAP-SUITE-B-192";
    default: return "WPA2-PSK-CCMP";
  }
}
static bool is(const char*&c,const char*w){ size_t n=strlen(w); if(strncmp(c,w,n)||(c[n]&&c[n]!=' '))return false; c+=n; while(*c==' ')c++; return true; }
static int id_of_locked(const char*c){ int i=atoi(c); return i>=0&&i<64&&net[i].used?i:-1; }
static void unquote(char*o,size_t n,const char*v){ size_t l=strlen(v); if(l>=2&&*v=='"'&&v[l-1]=='"'){ v++; l-=2; if(l>=n)l=n-1; memcpy(o,v,l); o[l]=0; return; } size_t k=0; for(;k+1<n&&v[2*k]&&v[2*k+1];k++){ unsigned x; if(sscanf(v+2*k,"%2x",&x)!=1)break; o[k]=(char)x; } o[k]=0; }
static int answer(const char*c,char*o,size_t n){
  if(!strncmp(c,"IFNAME=",7)){ if(strncmp(c+7,"wlan0 ",6))return snprintf(o,n,"FAIL\n"); c+=13; }
  if(is(c,"PING"))return snprintf(o,n,"PONG\n");
  if(is(c,"TERMINATE")){ pthread_mutex_lock(&mu); stop=true; pthread_cond_signal(&cv); pthread_mutex_unlock(&mu); return snprintf(o,n,"OK\n"); }
  if(is(c,"INTERFACE_ADD")){ pthread_mutex_lock(&mu); have=true; pthread_mutex_unlock(&mu); return snprintf(o,n,"OK\n"); }
  if(is(c,"INTERFACE_REMOVE")){ ask(-2); pthread_mutex_lock(&mu); have=false; pthread_mutex_unlock(&mu); return snprintf(o,n,"OK\n"); }
  if(is(c,"STATUS")){
    pthread_mutex_lock(&mu); int id=cur; Air a=now; pthread_mutex_unlock(&mu);
    if(id<0)return snprintf(o,n,"wpa_state=DISCONNECTED\naddress=02:6d:73:68:00:02\n");
    return snprintf(o,n,"bssid=%02x:%02x:%02x:%02x:%02x:%02x\nfreq=%d\nssid=%s\nid=%d\nmode=station\npairwise_cipher=CCMP\ngroup_cipher=CCMP\nkey_mgmt=%s\nwpa_state=COMPLETED\naddress=02:6d:73:68:00:02\n",a.bssid[0],a.bssid[1],a.bssid[2],a.bssid[3],a.bssid[4],a.bssid[5],a.freq,a.ssid,id,lock(a.sec));
  }
  if(is(c,"SIGNAL_POLL")){ Air a=air(); return snprintf(o,n,"RSSI=%d\nLINKSPEED=%d\nNOISE=-95\nFREQUENCY=%d\nWIDTH=%d MHz\n",a.rssi,a.speed,a.freq,a.width); }
  if(is(c,"ADD_NETWORK")){
    pthread_mutex_lock(&mu);
    int r=-1; for(int i=0;i<64;i++)if(!net[i].used){ net[i]={}; net[i].used=true; r=i; break; }
    pthread_mutex_unlock(&mu);
    return r>=0?snprintf(o,n,"%d\n",r):snprintf(o,n,"FAIL\n");
  }
  if(is(c,"SET_NETWORK")){
    pthread_mutex_lock(&mu);
    int i=id_of_locked(c);
    if(i>=0&&(c=strchr(c,' '))){ while(*c==' ')c++; if(is(c,"ssid"))unquote(net[i].ssid,33,c); else if(is(c,"key_mgmt")){ strncpy(net[i].key,c,sizeof(net[i].key)-1); net[i].key[sizeof(net[i].key)-1]=0; } }
    pthread_mutex_unlock(&mu);
    return snprintf(o,n,i>=0?"OK\n":"FAIL\n");
  }
  if(is(c,"GET_NETWORK")){
    pthread_mutex_lock(&mu);
    int i=id_of_locked(c); int k=0;
    if(i<0||!(c=strchr(c,' ')))k=snprintf(o,n,"FAIL\n");
    else { while(*c==' ')c++; if(is(c,"ssid"))k=snprintf(o,n,"\"%s\"",net[i].ssid); else if(is(c,"key_mgmt"))k=snprintf(o,n,"%s",net[i].key[0]?net[i].key:"NONE"); else k=snprintf(o,n,"*"); }
    pthread_mutex_unlock(&mu);
    return k;
  }
  if(is(c,"LIST_NETWORKS")){
    pthread_mutex_lock(&mu);
    int k=snprintf(o,n,"network id / ssid / bssid / flags\n");
    for(int i=0;i<64&&k<(int)n-80;i++)if(net[i].used)k+=snprintf(o+k,n-k,"%d\t%s\tany\t%s\n",i,net[i].ssid,i==cur?"[CURRENT]":net[i].enabled?"":"[DISABLED]");
    pthread_mutex_unlock(&mu);
    return k;
  }
  if(is(c,"SELECT_NETWORK")||is(c,"ENABLE_NETWORK")){
    pthread_mutex_lock(&mu);
    int i=id_of_locked(c);
    if(i>=0){ net[i].enabled=true; want=i; pthread_cond_signal(&cv); }
    pthread_mutex_unlock(&mu);
    return snprintf(o,n,i>=0?"OK\n":"FAIL\n");
  }
  bool gone=is(c,"REMOVE_NETWORK");
  if(gone||is(c,"DISABLE_NETWORK")){
    bool all=!strncmp(c,"all",3);
    pthread_mutex_lock(&mu);
    int i=all?-1:id_of_locked(c);
    for(int k=0;k<64;k++)if(all||k==i){ if(k==cur){ want=-2; pthread_cond_signal(&cv); } net[k].enabled=false; if(gone)net[k].used=false; }
    pthread_mutex_unlock(&mu);
    return snprintf(o,n,"OK\n");
  }
  if(is(c,"DISCONNECT")){ ask(-2); return snprintf(o,n,"OK\n"); }
  if(is(c,"RECONNECT")||is(c,"REASSOCIATE")){
    pthread_mutex_lock(&mu);
    if(cur<0)for(int i=0;i<64;i++)if(net[i].used&&net[i].enabled){ want=i; pthread_cond_signal(&cv); break; }
    pthread_mutex_unlock(&mu);
    return snprintf(o,n,"OK\n");
  }
  if(is(c,"SCAN_RESULTS")){
    Air a=air(); int k=snprintf(o,n,"bssid / frequency / signal level / flags / ssid\n");
    if(a.on)k+=snprintf(o+k,n-k,"%02x:%02x:%02x:%02x:%02x:%02x\t%d\t%d\t[%s][ESS]\t%s\n",a.bssid[0],a.bssid[1],a.bssid[2],a.bssid[3],a.bssid[4],a.bssid[5],a.freq,a.rssi,scan_flags(a.sec),a.ssid);
    Air extra[32]; int m=air_scan(extra,32);
    for(int i=0;i<m&&k<(int)n-128;i++){
      if(a.on&&!strcmp(extra[i].ssid,a.ssid))continue;
      k+=snprintf(o+k,n-k,"%02x:%02x:%02x:%02x:%02x:%02x\t%d\t%d\t[%s][ESS]\t%s\n",extra[i].bssid[0],extra[i].bssid[1],extra[i].bssid[2],extra[i].bssid[3],extra[i].bssid[4],extra[i].bssid[5],extra[i].freq,extra[i].rssi,scan_flags(extra[i].sec),extra[i].ssid);
    }
    return k;
  }
  if(is(c,"GET"))return is(c,"country")?snprintf(o,n,"CN"):snprintf(o,n,"FAIL\n");
  if(is(c,"GET_CONNECTION_CAPABILITY"))return snprintf(o,n,"\n");
  if(is(c,"GET_REQUIRE_PMF")){ pthread_mutex_lock(&mu); Air a=now; pthread_mutex_unlock(&mu); return snprintf(o,n,"%d\n",a.sec==4||a.sec==5||a.sec==6||a.sec==9); }
  if(!strncmp(c,"P2P_",4)||!strncmp(c,"WPS_",4)||!strncmp(c,"GET_",4))return snprintf(o,n,"FAIL\n");
  return snprintf(o,n,"OK\n"); }
PUB int wpa_main(int argc,char**argv){ const char*path="/data/service/el1/public/wifi/sockets/wpa/wlan0"; for(int i=0;i<argc;i++)if(argv[i]&&!strncmp(argv[i],"-g@abstract:",12))path=argv[i]+12; // as the service starts it
  stop=false; cur=want=-1; memset(net,0,sizeof net); sockaddr_un u={}; u.sun_family=AF_UNIX; strncpy(u.sun_path+1,path,sizeof u.sun_path-2); /* the caller names it in full length */ sock=socket(AF_UNIX,SOCK_DGRAM|SOCK_CLOEXEC,0); if(bind(sock,(sockaddr*)&u,sizeof u)){ LOG("the login part cannot listen"); close(sock); return -1; }
  pthread_t t; pthread_create(&t,0,follow,0); LOG("the pretended Wi-Fi login is ready"); static char in[4096],out[8192];
  while(!stop){ sockaddr_un f; socklen_t l=sizeof f; ssize_t n=recvfrom(sock,in,sizeof in-1,0,(sockaddr*)&f,&l); if(n<0)continue; in[n]=0; int k=answer(in,out,sizeof out); if(k<0)k=0; if(k>(int)sizeof out)k=sizeof out; sendto(sock,out,k,0,(sockaddr*)&f,l); }
  pthread_join(t,0); lost(3,true); close(sock); sock=-1; return 0; }
// the same library is also the hotspot's place: there is none
PUB int ap_main(int,char**){ return -1; } PUB void*getHostapd(){ return 0; }
