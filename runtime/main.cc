// Start of a process: maps the program and its (patched) C library, builds the stack a HarmonyOS program expects, enters it.
#include "arena.h"
void daemon_main();
#include <stdarg.h>
struct __attribute__((packed,may_alias)) U8{ u64 v; };
extern "C" { void*memcpy(void*d,const void*s,u64 n){ u8*a=(u8*)d; const u8*b=(const u8*)s; for(;n>=8;n-=8,a+=8,b+=8)((U8*)a)->v=((const U8*)b)->v; while(n--){ *a++=*b++; asm volatile(""); } return d; }
// 64 位通用寄存器步长填充/比较（严格遵守 -mgeneral-regs-only），避免每次 slab 清零与路径比较退化为逐字节循环
void*memset(void*d,int c,u64 n){ u8*a=(u8*)d; u64 v=(u8)c; v|=v<<8; v|=v<<16; v|=v<<32; for(;n>=8;n-=8,a+=8)((U8*)a)->v=v; while(n--){ *a++=(u8)c; asm volatile(""); } return d; }
int memcmp(const void*a,const void*b,u64 n){ const u8*x=(const u8*)a,*y=(const u8*)b; for(;n>=8;n-=8,x+=8,y+=8){ if(((const U8*)x)->v!=((const U8*)y)->v){ for(int i=0;i<8;i++)if(x[i]!=y[i])return x[i]-y[i]; } } for(;n--;x++,y++)if(*x!=*y)return *x-*y; return 0; }
u64 strlen(const char*s){ const char*p=s; while(*p){ p++; asm volatile(""); } return p-s; }
void rt_jump(u64 sp,u64 pc); void rt_entry(); }
char root[256]; int rootlen; int trace; const char*prog;
bool pac_trap;
static int fmt(char*b,int cap,const char*f,va_list a){ int n=0; auto put=[&](char c){ if(n<cap-1)b[n++]=c; }; for(;*f;f++){ if(*f!='%'){ put(*f); continue; } f++; if(*f=='s'){ const char*s=va_arg(a,const char*); if(!s)s="(null)"; while(*s)put(*s++); } else if(*f=='d'||*f=='x'){ u64 v=va_arg(a,u64); int base=*f=='d'?10:16; if(base==10&&(i64)v<0){ put('-'); v=-v; } char t[24]; int k=0; do t[k++]="0123456789abcdef"[v%base]; while(v/=base); while(k)put(t[--k]); } else put(*f); } b[n]=0; return n; }
void say(const char*f,...){ char b[700]; va_list a; va_start(a,f); int n=fmt(b,700,f,a); va_end(a); char p[300]; int d=2; if(rootlen){ memcpy(p,root,rootlen); memcpy(p+rootlen,"/../run/rt.log",15); d=(int)sc(N_openat,-100,(u64)p,02101|02000000,0600); if(d<0)d=2; } sc(N_write,d,(u64)b,n); if(d!=2)sc(N_close,d); }   // services close their stderr
void die(const char*f,...){ char b[700]; va_list a; va_start(a,f); int n=fmt(b,699,f,a); va_end(a); b[n]='\n'; sc(N_write,2,(u64)b,n+1); for(;;)sc(N_exit_group,127); }

struct Eh{ u8 id[16]; u16 type,mach; u32 ver; u64 entry,phoff,shoff; u32 flags; u16 ehsize,phsize,phnum,shsize,shnum,shstr; };
struct Ph{ u32 type,flags; u64 off,va,pa,fsz,msz,align; };
struct Img{ u64 entry,phdr,base; int phnum; char interp[200]; };
static i64 openg(const char*p){ char b[600]; if(rootlen+strlen(p)>=600)return -ENAMETOOLONG; memcpy(b,root,rootlen); memcpy(b+rootlen,p,strlen(p)+1); return sc(N_openat,-100,(u64)b,02000000); }
static int load(const char*p,Img&r,bool libc){ i64 fd=openg(p); if(fd<0)return fd; Eh e; if(sc(N_pread,fd,(u64)&e,64,0)!=64||*(u32*)e.id!=0x464c457f||e.mach!=183||e.phnum>24){ sc(N_close,fd); return -8; }
  Ph h[24]; sc(N_pread,fd,(u64)h,e.phnum*56,e.phoff); u64 lo=~0ul,hi=0; r.interp[0]=0; r.phdr=0; for(int i=0;i<e.phnum;i++){ if(h[i].type==1){ if(h[i].va<lo)lo=h[i].va; if(h[i].va+h[i].msz>hi)hi=h[i].va+h[i].msz; } if(h[i].type==3&&h[i].fsz<200)sc(N_pread,fd,(u64)r.interp,h[i].fsz,h[i].off); }
  lo&=~4095ul; hi=(hi+4095)&~4095ul; u64 isl=0; i64 ifd=-1; if(libc){ char q[256]; int n=strlen(p); memcpy(q,p,n); memcpy(q+n,".stubs",7); ifd=openg(q); if(ifd>=0)isl=(sc(N_lseek,ifd,0,2)+4095)&~4095ul; else say("msh: %s missing, all calls go through signals\n",q); }
  u64 m=sc(N_mmap,e.type==2?lo:0,hi-lo+isl,0,0x22|(e.type==2?0x100000:0),-1,0); if(m>-4096ul)return (int)m; r.base=m-lo;
  for(int i=0;i<e.phnum;i++)if(h[i].type==1){ int pr=(h[i].flags&4?1:0)|(h[i].flags&2?2:0)|(h[i].flags&1?4:0); u64 a=r.base+(h[i].va&~4095ul),fe=r.base+h[i].va+h[i].fsz,me=r.base+h[i].va+h[i].msz,fpe=(fe+4095)&~4095ul;
    if(h[i].fsz){ i64 k=sc(N_mmap,a,fe-a,pr,0x12,fd,h[i].off&~4095ul); if(k<0&&k>-4096)return k; } else fpe=a; if(me>fe){ if((pr&2)&&fe<fpe)memset((void*)fe,0,fpe-fe); u64 z=(me+4095)&~4095ul; if(z>fpe)sc(N_mmap,fpe,z-fpe,pr,0x32,-1,0); }
    if(e.phoff>=h[i].off&&e.phoff<h[i].off+h[i].fsz)r.phdr=r.base+h[i].va+e.phoff-h[i].off; }
  if(isl){ i64 k=sc(N_mmap,m+hi-lo,isl,5,0x12,ifd,0); if(k<0&&k>-4096)return k; if(*(u64*)(m+hi-lo)!=(u64)rt_entry)die("msh: %s was patched for another runtime",p); } if(ifd>=0)sc(N_close,ifd);
  r.entry=r.base+e.entry; r.phnum=e.phnum; sc(N_close,fd); return 0; }
// msh ROOT PROGRAM ARGV0 ARGS...   (before ROOT: "T123:" gives the program HarmonyOS' access token 123; a leading '+' of ROOT: started by a HarmonyOS program, the filter is already there; '!': log the calls)
extern "C" void rt_main(u64*sp){ int argc=(int)sp[0]; char**av=(char**)(sp+1); if(argc==3&&eq(av[1],"-d")){ rootlen=strlen(av[2]); if(rootlen>250)die("path"); memcpy(root,av[2],rootlen+1); daemon_main(); } if(argc==3&&eq(av[1],"-b")){ rootlen=strlen(av[2]); if(rootlen>250)die("path"); memcpy(root,av[2],rootlen+1); if(!arena_look())die("no HarmonyOS here"); rootlen=0; binder_show(); sc(N_exit_group,0); } if(argc<4)die("usage: msh ROOT PROGRAM ARGV0 [ARGS...]"); char*r=av[1]; u64 token=0; if(*r=='T'){ for(r++;*r>='0'&&*r<='9';r++)token=token*10+*r-'0'; if(*r++!=':')die("msh: bad token"); } bool inherited=*r=='+'; if(inherited)r++; if(*r=='!'){ trace=1; r++; } bool first=*r=='1'; if(first)r++;
  rootlen=strlen(r); if(rootlen>=255||r[0]!='/')die("msh: bad root"); memcpy(root,r,rootlen+1);
  prog=av[2];
  char**ev=av+argc+1; int ne=0; while(ev[ne])ne++; u64*aux=(u64*)(ev+ne+1); u64 hwcap=0,hwcap2=0; int na=0; while(aux[na*2]){ if(aux[na*2]==16)hwcap=aux[na*2+1]; else if(aux[na*2]==26)hwcap2=aux[na*2+1]; na++; } na++;
  // 华为 Android 12 / HarmonyOS 4.x 的 5.10 内核在 fork() 后不会保留 B-key (APIBKey)，开启 PAC 会触发 autibsp (FEAT_FPAC) SIGILL。
  // 优先通过 PR_PAC_SET_ENABLED_KEYS 禁用用户态 PAC 密钥，被内核拒绝时再回退到 SIGILL xpaclri 兜底。
  install_sigsys();
  if(hwcap&(1ul<<30)){ i64 pac_ctl=sc(N_prctl,60,0xf,0,0); if(pac_ctl<0)pac_ctl=sc(N_prctl,60,2,0,0); if(pac_ctl<0){ pac_trap=true; install_sigill(); } if(first)say("msh: pac hwcap=%x hwcap2=%x ctl=%d\n",hwcap,hwcap2,pac_ctl); }
  // Some Androids (Xiaomi's) hold an app that is just starting to the larger cores; what it starts meanwhile stays there, so all of HarmonyOS would share five cores of eight. All of them again: Android's kernel decides
  if(!inherited){ u64 all=~0ul; sc(122,0,8,(u64)&all); }
  Img m,in; in.entry=0; int e=load(av[2],m,false); if(e)die("msh: %s: error %d",av[2],(u64)(i64)-e); if(m.interp[0]&&(e=load(m.interp,in,true)))die("msh: %s: error %d",m.interp,(u64)(i64)-e);
  int gc=argc-3; u64 nv=1+gc+1+ne+1+na*2; u64*v=(u64*)(((u64)__builtin_alloca(nv*8+32)+15)&~15ul); u64*w=v; *w++=gc; for(int i=0;i<gc;i++)*w++=(u64)av[3+i]; *w++=0; for(int i=0;i<ne;i++)*w++=(u64)ev[i]; *w++=0;
  for(int i=0;i<na;i++){ u64 k=aux[i*2],x=aux[i*2+1]; if(k==3)x=m.phdr; else if(k==5)x=m.phnum; else if(k==7)x=in.entry?in.base:0; else if(k==9)x=m.entry; else if(k==31)x=(u64)av[2]; else if(k>=11&&k<=14)x=0; else if(k==23)x=0; *w++=k; *w++=x; }
  // Read the host release before the guest sees the emulated uname in sys.cc.
  char uts[6][65];
  if(!sc(160,(u64)uts))skip_dma_buf_names=pre(uts[2],"4.19.");
  arena_attach(); if(token&&arena_have())ids.token=token; if(first){ if(!arena_have())die("msh: start `msh -d ROOT` first"); A->init_pid=mypid(); } if(!inherited)sc(49,(u64)root);
  { const char*n=av[2]; for(const char*q=n;*q;q++)if(*q=='/')n=q+1; sc(N_prctl,15,(u64)n); }
  lone_page(); if(!inherited&&(e=install_filter()))die("msh: seccomp: error %d",(u64)(i64)-e);
  rt_jump((u64)v,in.entry?in.entry:m.entry); }
