// The colour styles of the camera app (XMAGE), worked out on the CPU from files of the firmware in /chip_prod/etc/camera/cnnmodel/xtcode:
//  - lut_extremePoint_*.dat: the colours at both ends of the three sliders. 12 tables of 17x17x17 colours, reds, greens, blues, 0 to 1023, blue runs fastest: hue 0, saturation 0, tone 0, hue 1,
//    saturation 1, tone 1, each in two kinds (the second is for faces). A slider at .5 changes nothing.
//  - xtcode_style*.om: a network that looks at the picture, 224x170 pixels in, 17x17x17 changes of colour out (om.h). Its inputs for brightness and faces stay 0.
#pragma once
#include "rule.h"
#include <pthread.h>
#include <time.h>
namespace style {
enum { N=17, T=N*N*N, W=224, H=170, GRID=128, LEVELS=17 }; typedef unsigned char u8; typedef unsigned short u16;
static const char*const DIR="/chip_prod/etc/camera/cnnmodel/xtcode/";
static const char*const ends[8]={nullptr,"01_ORIGIN","02_FUJI","03_ROMANTIC","04_ANIME","05_VIVID","06_BRIGHT","07_GRAY"};
struct File:om::File { File(const char*a,const char*b="",const char*c=""){ char s[256]; if(snprintf(s,sizeof s,"%s%s%s%s",DIR,a,b,c)<(int)sizeof s)open(s); } };
static bool here(){ static int k=-1; if(k<0){ File f("lut_extremePoint_","02_FUJI",".dat"); k=f.n==12*3*T*2; } return k==1; }
// ---- the network ----
struct Net { om::Net net; int type=0; void clear(){ net.clear(); type=0; }
  bool load(int t){ if(type==t)return net.n; clear(); type=t; if(t<2||t>6)return false; char s[256]; if(snprintf(s,sizeof s,"%sxtcode_style%c.om",DIR,'A'+t-2)>=(int)sizeof s||!net.load(s))return false; if(net.iw!=W||net.ih!=H)net.clear(); return net.n; }
  // rgb: 3 planes of 224x170, 0 to 1. out: how much is added to each of the 17x17x17 colours
  bool run(const float*rgb,float*out){ if(!net.n||!net.run(rgb,out,3*T))return false;
    // smoothed, otherwise even skies get stripes
    static const int st[3]={1,N,N*N}; float*o=(float*)malloc(3*T*4); if(!o)return false; for(int r=0;r<6;r++){ const int s=st[r%3]; memcpy(o,out,3*T*4); for(int i=0;i<3*T;i++){ const int k=i%T/s%N; out[i]=(2*o[i]+o[k?i-s:i]+o[k<N-1?i+s:i])*.25f; } } free(o); return true; } };
// ---- colours to colours ----
struct Rgb { float c[3]; };
// a: 3 planes of 17x17x17. The straight way between the eight around it
static Rgb look(const float*a,Rgb v){ int b[3]; float t[3]; for(int i=0;i<3;i++){ float x=v.c[i]*(N-1); x=x<0?0:x>N-1?N-1:x; b[i]=(int)x; if(b[i]>N-2)b[i]=N-2; t[i]=x-(float)b[i]; } const int o=(b[0]*N+b[1])*N+b[2]; Rgb r; for(int k=0;k<3;k++){ const float*p=a+k*T+o; auto l=[&](int i){ return p[i]+(p[i+1]-p[i])*t[2]; }; const float q=l(0)+(l(N)-l(0))*t[1],s=l(N*N)+(l(N*N+N)-l(N*N))*t[1]; r.c[k]=q+(s-q)*t[0]; } return r; }
static void same(float*a){ for(int i=0;i<T;i++){ a[i]=(float)(i/(N*N))/(N-1); a[T+i]=(float)(i/N%N)/(N-1); a[2*T+i]=(float)(i%N)/(N-1); } }
struct Want { int type=1; float v[3]={.5f,.5f,.5f}; bool plain()const{ return type<2||type>7?(type!=1||(v[0]==.5f&&v[1]==.5f&&v[2]==.5f)):false; } bool operator==(const Want&o)const{ return type==o.type&&v[0]==o.v[0]&&v[1]==o.v[1]&&v[2]==o.v[2]; } };
// what the pump uses: for every second V and U and every 16 steps of Y the new Y, V and U, 16 times as fine
struct Table { short at[GRID*GRID][LEVELS][4]; };
static pthread_mutex_t l=PTHREAD_MUTEX_INITIALIZER; static pthread_cond_t c=PTHREAD_COND_INITIALIZER; static Want want; static bool running,fresh,full; static Table*tabs[3]; static int now=-1,last; // three: the pump may still use the one before
static float*small; static long long fed;
static long long ms(){ timespec t; clock_gettime(CLOCK_MONOTONIC,&t); return t.tv_sec*1000ll+t.tv_nsec/1000000; }
static bool tables(const Want&w,const float*base,Table*t){ float*a=(float*)malloc(4*3*T*4); if(!a)return false; float*s[4]={a,a+3*T,a+6*T,a+9*T}; int n=0; for(int i=0;i<4;i++)same(s[i]); const float*id=s[3]; bool use[3]={};
  if(base&&w.type>1&&w.type<7){ for(int i=0;i<3*T;i++)a[i]=id[i]+base[i]; n=1; }
  File e("lut_extremePoint_",ends[w.type],".dat"),g("toBlackWhiteLut",".dat"); const u16*q=(const u16*)e.p; if(e.n!=12*3*T*2){ free(a); return false; }
  float mid[3]={w.v[0],w.v[1],w.v[2]}; rule::sliders(w.type,mid); float*d[3]; float*b=(float*)malloc(3*3*T*4); if(!b){ free(a); return false; } for(int k=0;k<3;k++){ float x=mid[k]*2-1; x=x<-1?-1:x>1?1:x; d[k]=b+k*3*T; const bool grey=k==2&&w.type==7; if(x>-.0001f&&x<.0001f&&!grey)continue; use[k]=true; const u16*z=q+(size_t)((x<0?0:6)+2*k)*3*T; const float f=x<0?-x:x; for(int i=0;i<3*T;i++){ const float m=grey&&g.n==3*T*2?(float)((const u16*)g.p)[i]/1023:id[i]; d[k][i]=m+((float)z[i]/1023-m)*f; } }
  for(int V=0;V<GRID;V++)for(int U=0;U<GRID;U++)for(int Y=0;Y<LEVELS;Y++){ const float y=((float)Y*16-16)/219,v=((float)V*2-127.5f)/224,u=((float)U*2-127.5f)/224; const Rgb in={{y+1.5748f*v,y-.1873f*u-.4681f*v,y+1.8556f*u}}; Rgb x=in; for(float&f:x.c)f=f<0?0:f>1?1:f; const Rgb cut=x; if(n)x=look(a,x); for(int k=0;k<3;k++)if(use[k])x=look(d[k],x);
    for(int k=0;k<3;k++)x.c[k]+=w.type==7?0:in.c[k]-cut.c[k]; /* colours outside of the table keep their distance, so that the edge does not show */ const float ny=.2126f*x.c[0]+.7152f*x.c[1]+.0722f*x.c[2]; auto put=[](float f,float m){ f=f<0?0:f>m?m:f; return (short)(f*16+.5f); }; short*e=t->at[V*GRID+U][Y]; e[0]=put(ny*219+16,255); e[1]=put((x.c[0]-ny)/1.5748f*224+128,255); e[2]=put((x.c[2]-ny)/1.8556f*224+128,255); e[3]=0; }
  free(a); free(b); return true; }
static void(*said)(const Want&,int net,int all);
static void*work(void*){ static Net net; static float base[3*T],next[3*T]; static Want had; int known=0,told=0; float*in=(float*)malloc(3*H*W*4); pthread_mutex_lock(&l); for(;;){ while(!fresh&&!full)pthread_cond_wait(&c,&l); const Want w=want; const bool changed=fresh||!(w==had); fresh=false; bool pic=full&&in; if(pic)memcpy(in,small,3*H*W*4); full=false; const int to=(last+1)%3; pthread_mutex_unlock(&l);
    const long long t0=ms(); long long t1=t0; bool ok=false; if(!w.plain()){ const bool ai=w.type>1&&w.type<7&&net.load(w.type); if(known!=w.type)known=0; if(ai&&pic&&net.run(in,next)){ const float f=known?.4f:1; for(int i=0;i<3*T;i++)base[i]=known?base[i]+(next[i]-base[i])*f:next[i]; known=w.type; } t1=ms(); if(!tabs[to])tabs[to]=(Table*)malloc(sizeof(Table)); ok=tabs[to]&&tables(w,known?base:nullptr,tabs[to]); } else { net.clear(); known=0; }
    if((changed||known!=told)&&said)said(w,known&&t1>t0?(int)(t1-t0):-1,(int)(ms()-t0)); told=known; had=w; pthread_mutex_lock(&l); if(ok)last=to; now=ok?to:-1; } }
static void set(const Want&w){ pthread_mutex_lock(&l); if(!(w==want)){ want=w; fresh=true; if(w.plain())now=-1; else if(!running){ small=(float*)malloc(3*H*W*4); pthread_t t; running=small&&!pthread_create(&t,nullptr,work,nullptr); if(running)pthread_detach(t); } fed=0; pthread_cond_signal(&c); } pthread_mutex_unlock(&l); }
// a look at the picture for the network, at once after a change and then every three seconds. NV21
static void feed(const u8*y,const u8*vu,int w,int h,int stride){ pthread_mutex_lock(&l); const long long t=ms(); if(running&&want.type>1&&want.type<7&&!full&&(!fed||t-fed>3000)){ fed=t; for(int j=0;j<H;j++)for(int i=0;i<W;i++){ int Y=0,V=0,U=0; for(int k=0;k<4;k++){ const int sx=(int)((2*i+(k&1))*(long long)w/(2*W)),sy=(int)((2*j+(k>>1))*(long long)h/(2*H)); const u8*q=vu+(size_t)(sy/2)*stride+(sx&~1); Y+=y[(size_t)sy*stride+sx]; V+=q[0]; U+=q[1]; } const float a=((float)Y*.25f-16)/219,v=((float)V*.25f-128)/224,u=((float)U*.25f-128)/224; const float r[3]={a+1.5748f*v,a-.1873f*u-.4681f*v,a+1.8556f*u}; for(int k=0;k<3;k++)small[(k*H+j)*W+i]=r[k]<0?0:r[k]>1?1:r[k]; } full=true; pthread_cond_signal(&c); } pthread_mutex_unlock(&l); }
static const Table*table(){ pthread_mutex_lock(&l); const Table*t=now<0?nullptr:tabs[now]; pthread_mutex_unlock(&l); return t; }
// rows from to to, both even, of an NV21 picture; the new one has rows of w
static void apply(const Table&t,const u8*y,const u8*vu,int stride,u8*o,int w,int h,int from,int to){ u8*oc=o+(size_t)w*h; for(int j=from;j+1<to;j+=2){ const u8*a=y+(size_t)j*stride,*b=a+stride,*q=vu+(size_t)(j/2)*stride; u8*A=o+(size_t)j*w,*B=A+w,*C=oc+(size_t)(j/2)*w;
    for(int x=0;x+1<w;x+=2){ const short(*r)[4]=t.at[(q[x]>>1)*GRID+(q[x+1]>>1)]; auto one=[&](int k,int n){ const short*e=r[k>>4]+n; return (u8)((e[0]*16+(e[4]-e[0])*(k&15)+128)>>8); }; const int m=(a[x]+a[x+1]+b[x]+b[x+1]+2)>>2; A[x]=one(a[x],0); A[x+1]=one(a[x+1],0); B[x]=one(b[x],0); B[x+1]=one(b[x+1],0); C[x]=one(m,1); C[x+1]=one(m,2); } } }
}
