// msh_zone FILE: keeps HarmonyOS on the time zone and the battery of the phone it runs on, while it runs. A service of init.msh.cfg, because only those have the permission to set the zone.
// It goes through HarmonyOS' time service, as Settings does, so every program is told and clocks change at once.
// FILE has "ZONE"; Droidmony writes it anew at every change. The clock itself is Android's.
// FILE may also be a terminal with a machine at the other end: "ZONE SECONDS.NANOSECONDS", "OFF", "RESTART", "RECOVERY", and
// "BATTERY PERCENT CHARGING PLUGGED", kept as the files of a driver in /dev/msh/class, which init.msh.cfg lays over /sys/class.
// "msh.clock" as FILE: the terminal the kernel's command line names there.
#include <dlfcn.h>
#include <fcntl.h>
#include <grp.h>
#include <poll.h>
#include <stdlib.h>
#include <termios.h>
#include <time.h>
#include <sys/inotify.h>
#include <sys/stat.h>
#include <sys/wait.h>
#include <unistd.h>
#include <stdio.h>
#include <string.h>
// libc++'s string: a short one lies in the object, its length times two in the first byte; a long one is {capacity|1, length, pointer}
typedef struct { union { struct { unsigned long cap,len; const char*p; } l; struct { unsigned char n; char s[23]; } s; }; } Str;
typedef struct { void*p; } Sp; // returned through x8, as C++ returns what has a destructor
#define N "_ZN4OHOS12MiscServices17TimeServiceClient"
#define STR "NSt3__h12basic_stringIcNS2_11char_traitsIcEENS2_9allocatorIcEEEE"
static void*find(void*l,const char*n){ void*f=dlsym(l,n); if(!f)printf("no %s\n",n); return f; }
static void*client(void*l){ void*f=find(l,N "11GetInstanceEv"); long room[4]={0}; if(!f)return 0; register void*x8 __asm__("x8")=room; register void*x9 __asm__("x9")=f; __asm__ volatile("blr x9":"+r"(x8),"+r"(x9)::"x0","x1","x2","x3","x4","x5","x6","x7","x10","x11","x12","x13","x14","x15","x16","x17","x18","x30","memory","cc","v0","v1","v2","v3","v4","v5","v6","v7","v16","v17","v18","v19","v20","v21","v22","v23","v24","v25","v26","v27","v28","v29","v30","v31"); return (void*)room[0]; }
static int now(void*l,void*c,char*o){ int(*get)(void*,Str*)=(int(*)(void*,Str*))find(l,N "11GetTimeZoneERNSt3__h12basic_stringIcNS2_11char_traitsIcEENS2_9allocatorIcEEEE"); if(!get)return -1; Str s; memset(&s,0,sizeof s); int e=get(c,&s); const char*p=s.s.n&1?s.l.p:s.s.s; snprintf(o,64,"%s",p?p:""); return e; }
static void*lib,*cl; static char have[64];
static void zone(const char*w){ if(!*w||!strcmp(w,have))return; if(!cl)cl=client(lib); char z[64]=""; if(!cl||now(lib,cl,z)||!*z)return; // the service is not there yet: again with the next look
  if(strcmp(w,z)){ int(*set)(void*,const Str*,int*)=(int(*)(void*,const Str*,int*))find(lib,N "11SetTimeZoneERKNSt3__h12basic_stringIcNS2_11char_traitsIcEENS2_9allocatorIcEEEERi"); if(!set)return; Str s; memset(&s,0,sizeof s); size_t k=strlen(w); int e=0; if(k<=22){ s.s.n=(unsigned char)(k*2); memcpy(s.s.s,w,k); } else { s.l.cap=(k+16)|1; s.l.len=k; s.l.p=w; } set(cl,&s,&e); printf("zone %s -> %s: %d\n",z,w,e); fflush(stdout); }
  strcpy(have,w); }
static void power(const char*how){ if(fork())return; for(int i=3;i<256;i++)close(i); setsid(); if(how)execl("/system/bin/reboot","reboot",how,(char*)0); else execl("/system/bin/reboot","reboot",(char*)0); _exit(1); }
static void put(const char*n,const char*v){ char p[128]; snprintf(p,128,"/dev/msh/class/power_supply/%s",n); int f=open(p,O_WRONLY|O_CREAT|O_CLOEXEC,0644); if(f<0)return; char b[64]; int k=snprintf(b,64,"%s\n",v); if(write(f,b,(size_t)k)==k)ftruncate(f,k); close(f); }
static void battery(int now,int charging,int plugged){ char v[24]; static const char*const same[]={"battery/type","Battery","battery/present","1","battery/health","Good","battery/technology","Li-ion","battery/temp","250","battery/voltage_now","3850000","battery/charge_full","5000000","battery/current_avg","0","usb/type","Mains"}; mkdir("/dev/msh/class/power_supply",0755); mkdir("/dev/msh/class/power_supply/battery",0755); mkdir("/dev/msh/class/power_supply/usb",0755);
  for(unsigned i=0;i<sizeof same/sizeof*same;i+=2)put(same[i],same[i+1]); snprintf(v,24,"%d",now); put("battery/capacity",v); snprintf(v,24,"%d",now*50000); put("battery/charge_now",v); put("battery/charge_counter",v); put("battery/current_now",charging?"1000000":plugged?"0":"-1000000"); put("battery/status",charging?"Charging":!plugged?"Discharging":now>=99?"Full":"Not charging"); put("usb/online",plugged?"1":"0"); }
static void line(char*b){ int p,c,g; if(!strcmp(b,"OFF")){ power("shutdown"); return; } if(!strcmp(b,"RESTART")){ power(0); return; } if(!strcmp(b,"RECOVERY")){ power("updater"); return; } if(sscanf(b,"BATTERY %d %d %d",&p,&c,&g)==3){ battery(p<0?0:p>100?100:p,c,g); return; } char z[64]=""; long long s=0,n=0; int k=sscanf(b,"%63s %lld.%lld",z,&s,&n); if(k==3&&s>1600000000){ struct timespec t; clock_gettime(CLOCK_REALTIME,&t); double d=(double)(s-t.tv_sec)+(double)(n-t.tv_nsec)*1e-9; if(d>.5||d<-.5){ t.tv_sec=s; t.tv_nsec=n; int e=clock_settime(CLOCK_REALTIME,&t); printf("clock moved by %.3f s: %d\n",d,e); fflush(stdout); } } if(k>=1&&strspn(z,"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_+-/")==strlen(z))zone(z); }
int main(int n,char**a){ const char*f=n>1?a[1]:"msh.clock"; static char cmd[8192]; if(!strcmp(f,"msh.clock")){ int c=open("/proc/cmdline",O_RDONLY); ssize_t k=c<0?0:read(c,cmd,sizeof cmd-1); if(c>=0)close(c); (void)k; f=strstr(cmd,"msh.clock="); if(!f)return 0; f+=10; cmd[(f-cmd)+strcspn(f," \n")]=0; }
  lib=dlopen("libtime_client.z.so",RTLD_NOW); if(!lib)lib=dlopen("/system/lib64/platformsdk/libtime_client.z.so",RTLD_NOW); if(!lib){ printf("%s\n",dlerror()); return 1; }
  int t=open(f,O_RDWR|O_NOCTTY|O_CLOEXEC); if(t>=0&&isatty(t)){ struct termios o; tcgetattr(t,&o); cfmakeraw(&o); tcsetattr(t,TCSANOW,&o); (void)!write(t,"HERE\n",5); struct group*g=getgrnam("dsmm_service"); if(g&&!fchown(t,0,g->gr_gid))fchmod(t,0660); /* it tells the other end about the developer mode on the same line (chip/teec.c) */ char b[256]; unsigned k=0; for(;;){ char c; ssize_t r=read(t,&c,1); while(waitpid(-1,0,WNOHANG)>0); if(r<=0){ sleep(1); continue; } if(c=='\n'){ b[k]=0; line(b); k=0; } else if(k<255)b[k++]=c; } }
  if(t>=0)close(t);
  char dir[256]="/dev/msh"; const char*sl=strrchr(f,'/'); if(sl&&sl>f&&(size_t)(sl-f)<sizeof dir){ memcpy(dir,f,(size_t)(sl-f)); dir[sl-f]=0; }
  int infd=inotify_init1(IN_NONBLOCK|IN_CLOEXEC);
  int wd=infd>=0?inotify_add_watch(infd,dir,IN_CLOSE_WRITE|IN_MOVED_TO|IN_CREATE):-1;
  for(;;){
    char b[128]; int d=open(f,O_RDONLY|O_CLOEXEC);
    if(d>=0){ ssize_t k=read(d,b,127); close(d); if(k>0){ b[k]=0; line(b); } }
    if(infd>=0&&wd<0)wd=inotify_add_watch(infd,dir,IN_CLOSE_WRITE|IN_MOVED_TO|IN_CREATE);
    if(wd>=0){
      struct pollfd p={infd,POLLIN,0};
      if(poll(&p,1,have[0]?60000:3000)>0){ char drain[512]; while(read(infd,drain,sizeof drain)>0){} }
    } else sleep(have[0]?30:3);
  } }
