// msh_follow: does in HarmonyOS what a person would do there after Android's connection has changed. A service of init.msh.cfg, because only those have the permissions.
// Wi-Fi: Android has gone to a network HarmonyOS has never seen: it is made known and joined (drivers/wifi says yes to the one Android is on). Each change is acted on once, so what is switched off in HarmonyOS stays off.
// SIM: mobile data belongs to the card that Android uses for it.
// Brightness: the one of Android.
#include <dlfcn.h>
#include <fcntl.h>
#include <net/if.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/inotify.h>
#include <sys/ioctl.h>
#include <sys/socket.h>
#include <unistd.h>
/// As in HarmonyOS' wifi_device_config.h, with room for what newer versions add.
typedef struct { char ssid[33]; unsigned char bssid[6]; int bssidType; char key[65]; int security,id; unsigned freq; int wapi,ipType; unsigned ip[5]; int hidden; char more[2048]; } Wifi;
static int value(const char*file,const char*k,char*o,int n){ char b[1200]; int f=open(file,O_RDONLY|O_CLOEXEC); if(f<0)return 0; long l=read(f,b,sizeof b-1); close(f); if(l<=0)return 0; b[l]=0; size_t kl=strlen(k); for(char*p=b;p&&*p;p=strchr(p,'\n'),p=p?p+1:p)if(!strncmp(p,k,kl)&&p[kl]=='='){ p+=kl+1; int i=(int)strcspn(p,"\n"); if(i>=n)i=n-1; memcpy(o,p,i); o[i]=0; return 1; } return 0; }
static void*lib(const char*n){ char p[120]; void*l=dlopen(n,RTLD_NOW); if(!l){ snprintf(p,120,"/system/lib64/platformsdk/%s",n); l=dlopen(p,RTLD_NOW); } if(!l)printf("msh_follow: %s\n",dlerror()); return l; }
static int linked(void){ struct ifreq r={0}; strcpy(r.ifr_name,"wlan0"); int s=socket(AF_INET,SOCK_DGRAM|SOCK_CLOEXEC,0),e=ioctl(s,SIOCGIFFLAGS,&r); close(s); return !e&&(r.ifr_flags&IFF_RUNNING); }
static int join(const char*ssid){ static int(*add)(const void*,int*),(*to)(int); if(!add){ void*l=lib("libwifi_sdk.z.so"); if(!l)return -1; add=(int(*)(const void*,int*))dlsym(l,"AddDeviceConfig"); to=(int(*)(int))dlsym(l,"ConnectTo"); if(!add||!to){ add=0; return -1; } }
  static Wifi w; memset(&w,0,sizeof w); strncpy(w.ssid,ssid,32); char t[24]="2"; value("/dev/msh/wifi","security",t,24); int s=atoi(t); w.security=s==0?0:s==4?3:s==6?6:2; if(s!=0&&s!=6)strcpy(w.key,"msh-no-password"); w.ipType=1; w.id=-1; int id=-1,e=add(&w,&id); if(!e)e=to(id); printf("msh_follow: a new Wi-Fi network: %d (as number %d)\n",e,id); fflush(stdout); return e; }
static int data(int slot){ static long me[256]; static int(*set)(void*,int); if(!set){ void*l=lib("libtel_cellular_data_api.z.so"); if(!l)return -1; void(*make)(void*)=(void(*)(void*))dlsym(l,"_ZN4OHOS9Telephony18CellularDataClientC1Ev"); /* no such thing in a version: its fields start as zeros */ set=(int(*)(void*,int))dlsym(l,"_ZN4OHOS9Telephony18CellularDataClient28SetDefaultCellularDataSlotIdEi"); if(!set)return -1; if(make)make(me); } int e=set(me,slot); printf("msh_follow: mobile data on card %d: %d\n",slot+1,e); fflush(stdout); return e; }
static int bright(unsigned n){ static long me[256]; static _Bool(*set)(void*,unsigned,unsigned,_Bool); if(!set){ void*l=lib("libdisplaymgr.z.so"); if(!l)return -1; void(*make)(void*)=(void(*)(void*))dlsym(l,"_ZN4OHOS15DisplayPowerMgr21DisplayPowerMgrClientC1Ev"); _Bool(*f)(void*,unsigned,unsigned,_Bool)=(_Bool(*)(void*,unsigned,unsigned,_Bool))dlsym(l,"_ZN4OHOS15DisplayPowerMgr21DisplayPowerMgrClient13SetBrightnessEjjb"); if(!make||!f){ printf("msh_follow: no way to set the brightness\n"); return -1; } make(me); set=f; } return set(me,n,0,0); }
static void*light(void*x){ const char*p="/dev/msh/brightness"; int in=inotify_init1(IN_CLOEXEC),had=0,no=0; while(inotify_add_watch(in,p,IN_CLOSE_WRITE)<0)sleep(2);
  for(;;){ char b[8]; int f=open(p,O_RDONLY|O_CLOEXEC); long l=f<0?-1:read(f,b,7); if(f>=0)close(f); int n=l>0?(b[l]=0,atoi(b)):0; if(n>0&&n!=had){ int e=bright((unsigned)n); if(e<0)return 0; if(!e){ if(++no%30==1)printf("msh_follow: the brightness is not taken yet\n"); sleep(1); continue; } if(!had)printf("msh_follow: brightness %d\n",n); had=n; no=0; }
    struct inotify_event e; if(read(in,&e,sizeof e)<=0)sleep(1); } }
int main(void){ pthread_t t;  char seen[40]="",now[40],b[8]; int quiet=0,slot=-1,tries=0,asked=0; freopen("/dev/kmsg","w",stdout); setvbuf(stdout,0,_IOLBF,0); pthread_create(&t,0,light,0);
  for(int t=0;;t++,sleep(2)){ if(t>12){ /* at the start HarmonyOS joins by itself what the app has written into its list */ if(!value("/dev/msh/wifi","ssid",now,40))now[0]=0; if(strcmp(now,seen)){ strcpy(seen,now); quiet=tries=0; } else if(now[0]&&tries<3){ if(linked())tries=3; else if(++quiet>=4){ quiet=0; tries=join(now)?tries+1:3; } } }
    int k=value("/dev/msh/sim1","data",b,8)&&*b=='1'; if(k!=slot&&value("/dev/msh/sim","data",b,8)&&(!data(k)||++asked==15)){ slot=k; asked=0; } // the telephony service comes up later than this; a version without a place for cards never answers
  } }
