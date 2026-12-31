// What the app writes about Android's Wi-Fi connection of the moment (Net.java), as seen from inside HarmonyOS. Empty: Android is not on Wi-Fi.
#pragma once
#include <stdint.h>
#include <stddef.h>
#include <string.h>
#include <stdlib.h>
#include <stdio.h>
#include <fcntl.h>
#include <unistd.h>
#include <pthread.h>
#include <time.h>
extern "C" int HiLogPrint(int type,int level,unsigned domain,const char*tag,const char*fmt,...);
#define LOG(...) HiLogPrint(3,4,0xD001566,"msh.wifi",__VA_ARGS__)
struct Air{ char ssid[33]; uint8_t bssid[6]; int rssi,freq,speed,sec,std,width; bool on; };
static inline int air_width(int std,int freq){ if(std>=8)return freq>=5925?320:160; if(std>=6)return freq>=5000?160:40; if(std>=5)return 80; if(std>=4)return freq>=5000?40:20; return 20; }
static inline Air air(){ Air a={}; char b[600]; int f=open("/dev/msh/wifi",O_RDONLY|O_CLOEXEC); if(f<0)return a; long n=read(f,b,sizeof b-1); close(f); if(n<=0)return a; b[n]=0;
  for(char*l=b;*l;){ char*e=strchr(l,'\n'); if(e)*e=0; char*v=strchr(l,'='); if(v){ *v++=0; if(!strcmp(l,"ssid"))strncpy(a.ssid,v,32); else if(!strcmp(l,"rssi"))a.rssi=atoi(v); else if(!strcmp(l,"freq"))a.freq=atoi(v); else if(!strcmp(l,"speed"))a.speed=atoi(v); else if(!strcmp(l,"security"))a.sec=atoi(v); else if(!strcmp(l,"standard"))a.std=atoi(v); else if(!strcmp(l,"width"))a.width=atoi(v); else if(!strcmp(l,"bssid")){ unsigned m[6]; if(sscanf(v,"%x:%x:%x:%x:%x:%x",m,m+1,m+2,m+3,m+4,m+5)==6)for(int i=0;i<6;i++)a.bssid[i]=(uint8_t)m[i]; } } if(!e)break; l=e+1; }
  a.on=a.ssid[0]&&a.freq>0; if(a.rssi>=0||a.rssi<-120)a.rssi=-60; if(a.width<=0)a.width=air_width(a.std,a.freq); return a; }
static inline int air_scan(Air*out,int cap){
  if(!out||cap<=0)return 0;
  FILE*f=fopen("/dev/msh/wifi_scan","re"); if(!f)return 0;
  char line[256]; int n=0;
  while(n<cap&&fgets(line,sizeof line,f)){
    char*e=strchr(line,'\n'); if(e)*e=0;
    char*p[6]={}; int k=0; char*cur=line; p[k++]=cur;
    while(k<6&&(cur=strchr(cur,'\t'))){ *cur++=0; p[k++]=cur; }
    if(k<6||!p[0][0])continue;
    Air a={}; strncpy(a.ssid,p[0],32);
    unsigned m[6]; if(sscanf(p[1],"%x:%x:%x:%x:%x:%x",m,m+1,m+2,m+3,m+4,m+5)!=6)continue;
    for(int i=0;i<6;i++)a.bssid[i]=(uint8_t)m[i];
    a.rssi=atoi(p[2]); if(a.rssi>=0||a.rssi<-120)a.rssi=-70;
    a.freq=atoi(p[3]); if(a.freq<=0)continue;
    a.sec=atoi(p[4]); a.std=atoi(p[5]); a.width=air_width(a.std,a.freq); a.speed=a.std>=6?1200:a.std>=5?866:150; a.on=true;
    out[n++]=a;
  }
  fclose(f); return n;
}
