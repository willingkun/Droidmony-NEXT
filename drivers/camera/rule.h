// How a colour style bends its sliders, from the instructions of libXTcode.so in the firmware. They are read from the file and gone through one by one in a memory of their own; the library is not loaded.
// Anything unexpected ends it, and the sliders stay as they are.
#pragma once
#include "om.h"
namespace rule {
using om::u8; using om::u32; using om::u64;
struct Cpu { const om::File&f; struct Seg { u64 at,off,n; bool run; } seg[8]; int nseg=0; struct Cell { u64 at; u32 v; } mem[128]; int n=0; u64 x[32],d[32]; bool N=false,Z=false,C=false,V=false; explicit Cpu(const om::File&F):f(F){ memset(x,0,sizeof x); memset(d,0,sizeof d); }
  bool head(){ if(f.n<64||memcmp(f.p,"\177ELF\2\1",6))return false; u64 at; om::u16 size,count; memcpy(&at,f.p+32,8); memcpy(&size,f.p+54,2); memcpy(&count,f.p+56,2); for(int i=0;i<count&&nseg<8;i++){ const u64 p=at+(u64)i*size; if(p>f.n||f.n-p<56)return false; u32 t[2]; u64 v[6]; memcpy(t,f.p+p,8); memcpy(v,f.p+p+8,48); if(t[0]==1&&v[0]<=f.n&&v[3]<=f.n-v[0])seg[nseg++]={v[1],v[0],v[3],(t[1]&1)!=0}; } return nseg; }
  const u8*code(u64 a)const{ for(int i=0;i<nseg;i++)if(seg[i].run&&a>=seg[i].at&&a-seg[i].at+4<=seg[i].n)return f.p+seg[i].off+(a-seg[i].at); return nullptr; }
  // the beginning of the first function that uses the text s
  u64 find(const char*s)const{ const size_t len=strlen(s)+1; u64 text=0; for(int i=0;i<nseg&&!text;i++)for(u64 k=1;k+len<=seg[i].n;k++){ const u8*p=f.p+seg[i].off+k; if(*p==(u8)*s&&!p[-1]&&!memcmp(p,s,len)){ text=seg[i].at+k; break; } } if(!text)return 0;
    for(int i=0;i<nseg;i++)if(seg[i].run)for(u64 k=0;k+8<=seg[i].n;k+=4){ u32 a,b; memcpy(&a,f.p+seg[i].off+k,4); memcpy(&b,f.p+seg[i].off+k+4,4); const u64 pc=seg[i].at+k; if((a&0x9f000000)!=0x90000000||(b&0xffc00000)!=0x91000000||(b>>5&31)!=(a&31)||page(a,pc)+(b>>10&4095)!=text)continue; for(u64 j=k;j+4<=seg[i].n&&k-j<4096;j-=4){ u32 c; memcpy(&c,f.p+seg[i].off+j,4); if((c&0xffc07fff)==0xa9807bfd)return seg[i].at+j; if(!j)break; } return 0; } return 0; }
  static u64 page(u32 a,u64 pc){ const long long i=(long long)((u64)((a>>5&0x7ffff)<<2|(a>>29&3))<<43)>>43; return (pc&~4095ull)+(u64)(i*4096); }
  u32 load(u64 a)const{ for(int i=n;i--;)if(mem[i].at==a)return mem[i].v; return 0; } bool store(u64 a,u32 v){ for(int i=0;i<n;i++)if(mem[i].at==a){ mem[i].v=v; return true; } if(n==128)return false; mem[n++]={a,v}; return true; }
  bool move(u64 a,int bytes,bool in,bool fp,int r){ if(bytes<4&&!in){ return true; /* only flags are that small */ } if((a&3)||bytes<4||bytes>8)return false; u64*z=fp?d:x; if(in){ z[r]=load(a)|(bytes==8?(u64)load(a+4)<<32:0); return true; } const u64 v=!fp&&r==31?0:z[r]; return store(a,(u32)v)&&(bytes<8||store(a+4,(u32)(v>>32))); }
  float s(int r)const{ float q; memcpy(&q,&d[r],4); return q; } void s(int r,float q){ d[r]=0; memcpy(&d[r],&q,4); }
  u64 reg(int r,bool wide)const{ const u64 v=r==31?0:x[r]; return wide?v:(u32)v; } void put(int r,u64 v,bool wide){ if(r!=31)x[r]=wide?v:(u32)v; }
  u64 sum(u64 a,u64 b,bool minus,bool flags,bool wide){ if(!wide)a=(u32)a,b=(u32)b; u64 r=minus?a-b:a+b; if(!wide)r=(u32)r; if(flags){ const int t=wide?63:31; N=r>>t&1; Z=!r; C=minus?a>=b:r<a; V=((minus?a^b:~(a^b))&(a^r))>>t&1; } return r; }
  bool yes(u32 c)const{ bool r=false; switch(c>>1){ case 0:r=Z; break; case 1:r=C; break; case 2:r=N; break; case 3:r=V; break; case 4:r=C&&!Z; break; case 5:r=N==V; break; case 6:r=N==V&&!Z; break; default:return true; } return r!=(c&1); }
  bool call(u64 pc){ x[31]=0x30000000; x[30]=1; for(int steps=0;steps<4000;steps++){ if(pc==1)return true; const u8*at=code(pc); if(!at)return false; u32 o; memcpy(&o,at,4); u64 to=pc+4; const int a=o&31,b=o>>5&31,e=o>>16&31; const bool wide=o>>31; auto jump=[&](int bits,int low){ const long long i=(long long)((u64)(o>>low)<<(64-bits))>>(64-bits); return pc+(u64)(i*4); };
      if((o&0xfffff01f)==0xd503201f){} else if(o==0xd65f03c0)to=x[30]; else if((o&0xfc000000)==0x14000000)to=jump(26,0); else if((o&0xfc000000)==0x94000000)x[0]=0; else if((o&0xff000010)==0x54000000){ if(yes(o&15))to=jump(19,5); }
      else if((o&0x7e000000)==0x34000000){ if((reg(a,wide)==0)==!(o>>24&1))to=jump(19,5); }
      else if((o&0x1f000000)==0x10000000)x[a]=wide?page(o,pc):0;
      else if((o&0x1f800000)==0x11000000){ const bool fl=o>>29&1; const u64 r=sum(wide?x[b]:(u32)x[b],(u64)(o>>10&4095)<<(o>>22&1?12:0),o>>30&1,fl,wide); if(fl)put(a,r,wide); else x[a]=r; }
      else if((o&0x1fe00000)==0x0b000000)put(a,sum(reg(b,wide),reg(e,wide)<<(o>>10&63),o>>30&1,o>>29&1,wide),wide);
      else if((o&0x7fe00000)==0x2a000000)put(a,reg(b,wide)|reg(e,wide)<<(o>>10&63),wide);
      else if((o&0x1f800000)==0x12800000){ const int h=(o>>21&3)*16; const u64 i=(u64)(o>>5&0xffff)<<h; const u32 k=o>>29&3; if(k==1)return false; put(a,k==3?(reg(a,true)&~(0xffffull<<h))|i:k==2?i:~i,wide); }
      else if((o&0x7fe00c00)==0x1a800000)put(a,yes(o>>12&15)?reg(b,wide):reg(e,wide),wide);
      else if((o&0x3a000000)==0x28000000){ const bool fp=o>>26&1,in=o>>22&1; const u32 k=o>>30,m=o>>23&3; const int by=fp?4<<k:k==2?8:4; if(by>8||k==3||!m||(!fp&&k==1))return false; const u64 i=(u64)(((long long)((u64)(o>>15&127)<<57)>>57)*by),p=x[b]+(m==1?0:i); if(!move(p,by,in,fp,a)||!move(p+(u64)by,by,in,fp,o>>10&31))return false; if(m!=2)x[b]+=i; }
      else if((o&0x3a000000)==0x38000000){ const bool fp=o>>26&1; const u32 z=o>>30,k=o>>22&3; if(k>1)return false; const int by=1<<z; u64 p=x[b]; if(o>>24&1)p+=(u64)(o>>10&4095)<<z; else { const u32 m=o>>10&3; if(o>>21&1||m==2)return false; const u64 i=(u64)((long long)((u64)(o>>12&511)<<55)>>55); if(m!=1)p+=i; if(m)x[b]+=i; } if(!move(p,by,k,fp,a))return false; }
      else if((o&0xffa0fc17)==0x1e202000){ /* fcmp of two, or with 0 */ if(o>>22&1)return false; const float p=s(b),q=o>>3&1?0:s(e); const bool odd=p!=p||q!=q; N=!odd&&p<q; Z=!odd&&p==q; C=odd||p>=q; V=odd; }
      else if((o&0xffe01fe0)==0x1e201000){ const u32 i=o>>13&255,v=(i>>7)<<31|((i>>6&1)?0x3e000000u:0x40000000u)|(i&63)<<19; float q; memcpy(&q,&v,4); s(a,q); }
      else if((o&0xffe00c00)==0x1e200800){ const float p=s(b),q=s(e); switch(o>>12&15){ case 0:s(a,p*q); break; case 1:s(a,p/q); break; case 2:s(a,p+q); break; case 3:s(a,p-q); break; case 4:s(a,p>q?p:q); break; case 5:s(a,p<q?p:q); break; default:return false; } }
      else if((o&0xffe00c00)==0x1e200c00)s(a,yes(o>>12&15)?s(b):s(e));
      else if((o&0xffc00000)==0x1f000000){ const float g=s(o>>10&31); const bool sub=o>>15&1,neg=o>>21&1; s(a,neg?(sub?fmaf(s(b),s(e),-g):-fmaf(s(b),s(e),g)):(sub?fmaf(-s(b),s(e),g):fmaf(s(b),s(e),g))); }
      else if((o&0xfffffc00)==0x1e204000)s(a,s(b)); else if((o&0xfffffc00)==0x1e270000)d[a]=(u32)reg(b,false); else if((o&0xfffffc00)==0x1e260000)put(a,(u32)d[b],false);
      else return false;
      pc=to; } return false; } };
// handed to the function: the number of the style, tone, saturation, hue
static const u64 GIVEN=0x20000000,KEPT=0x10000000; enum { TYPE=0x34 };
static bool one(const om::File&f,u64 at,int type,const float*in,u64&place,float&out){ Cpu c(f); if(!c.head())return false; c.x[0]=KEPT; c.x[1]=GIVEN; u32 v[4]={(u32)type,0,0,0}; memcpy(v+1,in,12); for(int i=0;i<4;i++)c.store(GIVEN+TYPE+4*(u64)i,v[i]); if(!c.call(at))return false; if(!place)for(int i=0;i<c.n;i++)if(c.mem[i].at<GIVEN&&c.mem[i].v==v[2])place=c.mem[i].at; if(!place)return false; const u32 r=c.load(place); memcpy(&out,&r,4); return out>=0&&out<=1; }
// v: hue, saturation, tone, 0 to 1. The first call, with a style that does not exist, finds where the saturation is kept
static bool sliders(int type,float*v){ static int state; static om::File f; static u64 at,place; if(!state){ state=-1; Cpu c(f); float r; const float probe[3]={.5f,.6180339f,.25f}; if(f.open("/chip_prod/lib64/libXTcode.so")&&c.head()&&(at=c.find("OnXtCodeTypeSteady"))&&one(f,at,99,probe,place,r)&&r==probe[1])state=1; } if(state<0)return false; const float in[3]={v[2],v[1],v[0]}; float r; if(!one(f,at,type,in,place,r))return false; v[1]=r; return true; }
}
