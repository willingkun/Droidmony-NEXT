// The network as HarmonyOS' services see it. An app may use sockets as it likes but may neither hear nor change how the phone is connected, so the
// kernel's side of that talk (netlink, interface ioctls, DHCP) is played here: "wlan0" while Android is on Wi-Fi, "rmnet0" for mobile data (drivers/sim/ril.cc), a cable "eth0" for anything else, all with the address Android gave the phone.
// Data goes straight through Android's own sockets.
#include "arena.h"
extern char root[]; extern int rootlen;
struct Nlh{ u32 len; u16 type,flags; u32 seq,pid; };
struct Un{ u16 fam; char p[108]; };
struct Cfg{ u32 ip,prefix,gw,dns,dns2,mtu,kind; bool has6; u8 ip6[16],gw6[16]; u32 p6; }; // run/net + /dev/msh/net_ext
enum{ LO=1,ETH=2,WLAN=3,RMNET=4,LAST=4 }; static const char*const IF[]={0,"lo","eth0","wlan0","rmnet0"}; static int byname(const char*n){ for(int i=1;i<=LAST;i++)if(eq(n,IF[i]))return i; return 0; }
struct Mac{ u8 b[6]; }; static Mac mac(int i){ return i==LO?Mac{}:Mac{{2,0x6d,0x73,0x68,0,(u8)(i-1)}}; }
static bool used;                                                           // this process has such a socket
static bool parse_v4(const char*s,u32&out){ u32 v=0; int part=0; u32 acc=0; bool any=false; for(;*s&&*s!='\n';s++){ if(*s>='0'&&*s<='9'){ acc=acc*10+(u32)(*s-'0'); if(acc>255)return false; any=true; } else if(*s=='.'){ if(!any||part>=3)return false; v|=acc<<(part*8); part++; acc=0; any=false; } else return false; } if(!any||part!=3)return false; v|=acc<<24; out=v; return true; }
static bool parse_v6(const char*s,u8 out[16]){
  u16 w[8]={}; int n=0,hole=-1; const char*p=s;
  while(*p&&*p!='\n'){
    if(*p==':'){ if(p[1]==':'){ if(hole>=0)return false; hole=n; p+=2; if(!*p||*p=='\n')break; continue; } p++; continue; }
    u32 val=0; int d=0;
    while(*p&&*p!=':'&&*p!='\n'){
      char c=*p++; u32 x=c>='0'&&c<='9'?(u32)(c-'0'):c>='a'&&c<='f'?(u32)(c-'a'+10):c>='A'&&c<='F'?(u32)(c-'A'+10):99;
      if(x>15||++d>4)return false; val=(val<<4)|x;
    }
    if(n>=8)return false; w[n++]=(u16)val;
  }
  if(hole>=0){ int tail=n-hole; if(tail<0||hole+tail>8)return false; for(int i=0;i<tail;i++)w[7-i]=w[n-1-i]; for(int i=hole;i<8-tail;i++)w[i]=0; }
  else if(n!=8)return false;
  for(int i=0;i<8;i++){ out[i*2]=(u8)(w[i]>>8); out[i*2+1]=(u8)(w[i]&255); }
  return true;
}
static void read_ext(Cfg&c){
  c.mtu=1500; c.p6=64;
  char b[600]; memcpy(b,root,rootlen); memcpy(b+rootlen,"/dev/msh/net_ext",17);
  i64 f=sc(N_openat,-100,(u64)b,02000000); if(f<0)return;
  i64 n=sc(N_read,f,(u64)b,sizeof b-1); sc(N_close,f); if(n<=0)return; b[n]=0;
  for(char*l=b;*l;){
    char*e=l; while(*e&&*e!='\n')e++; bool more=*e=='\n'; *e=0;
    char*v=l; while(*v&&*v!='=')v++;
    if(*v=='='){
      *v++=0;
      if(eq(l,"dns2"))parse_v4(v,c.dns2);
      else if(eq(l,"mtu")){ u32 m=0; for(const char*p=v;*p>='0'&&*p<='9';p++)m=m*10+(u32)(*p-'0'); if(m>=576&&m<=9000)c.mtu=m; }
      else if(eq(l,"ip6")&&v[0])c.has6=parse_v6(v,c.ip6);
      else if(eq(l,"ip6_gw")&&v[0])parse_v6(v,c.gw6);
      else if(eq(l,"ip6_prefix")){ u32 p=0; for(const char*q=v;*q>='0'&&*q<='9';q++)p=p*10+(u32)(*q-'0'); if(p<=128)c.p6=p; }
    }
    if(!more)break; l=e+1;
  }
}
static Cfg cfg(){ Cfg c={}; char b[400]; memcpy(b,root,rootlen); memcpy(b+rootlen,"/../run/net",12); i64 f=sc(N_openat,-100,(u64)b,02000000); if(f<0){ c.mtu=1500; return c; } i64 n=sc(N_read,f,(u64)b,200); sc(N_close,f); u32 v[5]={}; int k=0; bool in=false; for(i64 i=0;i<n&&k<5;i++){ if(b[i]>='0'&&b[i]<='9'){ v[k]=v[k]*10+(b[i]-'0'); in=true; } else if(in){ k++; in=false; } } c.ip=v[0]; c.prefix=v[1]; c.gw=v[2]; c.dns=v[3]; c.kind=v[4]; read_ext(c); return c; }
static bool has(u32&m,int i){ return __atomic_load_n(&m,__ATOMIC_ACQUIRE)>>i&1; } static bool turn(u32&m,int i,bool on){ u32 b=1u<<i,o=on?__atomic_fetch_or(&m,b,__ATOMIC_ACQ_REL):__atomic_fetch_and(&m,~b,__ATOMIC_ACQ_REL); return !!(o&b)!=on; }
/// Is there a connection behind it: eth0 仅 kind==1，rmnet0 仅 kind==3，wlan0 由 wpa.cc 维护登录态。
static bool carrier(int i,const Cfg&c){ return i==LO||(i==ETH?c.kind==1:i==RMNET?c.kind==3:has(A->net.link,i)); }
static u32 mask(u32 p){ return p?__builtin_bswap32(~0u<<(32-(p>32?32:p))):0; }
// ---- sockets ---- a datagram socket that sends to itself: its queue holds the answers. Its name says what it is: 0 "mshnl" protocol instance number
enum{ IP=20,ARP=21 };                                                        // beside the netlink protocols: packet sockets, for DHCP and "who has this address"
static const int NAME=2+1+5+1+16;
static void hex(char*w,u64 v){ for(int i=0;i<8;i++)w[i]="0123456789abcdef"[v>>(28-4*i)&15]; }
static void mkname(Un&u,int proto,u32 id){ u.fam=1; u.p[0]=0; memcpy(u.p+1,"mshnl",5); u.p[6]='A'+proto; hex(u.p+7,A->magic); hex(u.p+15,id); }
static int ours(const void*a,u32 l,u32*id=0){ const Un*u=(const Un*)a; if(l!=(u32)NAME||u->fam!=1||u->p[0]||memcmp(u->p+1,"mshnl",5))return -1; if(id){ *id=0; for(int i=0;i<8;i++){ char c=u->p[15+i]; *id=*id<<4|(u32)(c<='9'?c-'0':c-'a'+10); } } return u->p[6]-'A'; }
static int which(u64 fd,u32*id=0){ if(!used)return -1; Un u; u32 l=sizeof u; return sc(204,fd,(u64)&u,(u64)&l)?-1:ours(&u,l,id); }
bool net_socket(u64*x,i64&r){ int p=(int)x[2]; if(x[0]==17)p=(u16)p==0x0608?ARP:(u16)p==0x0008?IP:22; else if(x[0]!=16||(p&&p!=15&&p!=16))return false; if(!arena_have())return false; r=sc(198,1,2|(x[1]&~15ul),0); if(r<0)return true; Un u; mkname(u,p,__atomic_add_fetch(&A->net.ids,1,__ATOMIC_RELAXED)); i64 e=sc(200,r,(u64)&u,NAME); if(e){ sc(N_close,r); r=e; return true; } used=true; return true; }
static void listen_on(int proto,u32 id){ if(proto==16)return; for(auto&l:A->net.l){ u64 z=0,v=(u64)(proto+1)<<32|id; if(__atomic_load_n(&l,__ATOMIC_RELAXED)==v||__atomic_compare_exchange_n(&l,&z,v,false,__ATOMIC_ACQ_REL,__ATOMIC_RELAXED))return; } }
static void tell_all(int proto,const void*b,u32 n){ static int s=-1; if(s<0)s=(int)sc(198,1,2|02000000|04000,0); if(s<0)return; for(auto&l:A->net.l){ u64 v=__atomic_load_n(&l,__ATOMIC_ACQUIRE); if((int)(v>>32)!=proto+1)continue; Un u; mkname(u,proto,(u32)v); if(sc(206,s,(u64)b,n,0x40,(u64)&u,NAME)==-111)__atomic_compare_exchange_n(&l,&v,0ul,false,__ATOMIC_ACQ_REL,__ATOMIC_RELAXED); } }
// ---- messages ----
struct Msg{ alignas(8) u8 b[3000]; u32 n=0,at=0; void begin(u16 type,u16 fl,const Nlh&q){ at=n; Nlh h={0,type,fl,q.seq,q.pid}; memcpy(b+n,&h,16); n+=16; } void raw(const void*p,u32 l){ memcpy(b+n,p,l); n+=l; while(n&3)b[n++]=0; } void attr(u16 t,const void*p,u32 l){ u16 h[2]={(u16)(l+4),t}; memcpy(b+n,h,4); n+=4; raw(p,l); } void a32(u16 t,u32 v){ attr(t,&v,4); } void end(){ u32 l=n-at; memcpy(b+at,&l,4); } };
static void link(Msg&m,const Nlh&q,u16 fl,int i,const Cfg&c){ bool lo=i==LO,on_c=carrier(i,c),up=lo||has(A->net.up,i)||(on_c&&(i==ETH||i==RMNET)),on=up&&on_c; struct{ u8 f,p; u16 type; int i; u32 flags,change; } h={0,0,(u16)(lo?772:1),i,lo?0x10049u:!up?0x1002u:on?0x11043u:0x1003u,~0u}; Mac a=mac(i); u8 o=lo?0:on?6:2,k=on; m.begin(16,fl,q); m.raw(&h,16); m.attr(3,IF[i],strlen(IF[i])+1); m.a32(4,lo?65536:c.mtu); m.attr(1,a.b,6); m.attr(16,&o,1); m.attr(33,&k,1); m.end(); }
static void addr(Msg&m,const Nlh&q,u16 type,u16 fl,int i,const Cfg&c){ bool lo=i==LO; u8 h[8]={2,(u8)(lo?8:c.prefix),0x80,(u8)(lo?254:0),(u8)i,0,0,0}; m.begin(type,fl,q); m.raw(h,8); u32 a=lo?0x0100007f:c.ip; m.a32(1,a); m.a32(2,a); if(!lo)m.a32(4,a|~mask(c.prefix)); m.attr(3,IF[i],strlen(IF[i])+1); m.end(); }
static void addr6(Msg&m,const Nlh&q,u16 type,u16 fl,int i,const Cfg&c){ u8 h[8]={10,(u8)(i==LO?128:c.p6),0,(u8)(i==LO?254:0),(u8)i,0,0,0}; u8 lo6[16]={0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,1}; m.begin(type,fl,q); m.raw(h,8); m.attr(1,i==LO?lo6:c.ip6,16); m.attr(3,IF[i],strlen(IF[i])+1); m.end(); }
static void route(Msg&m,const Nlh&q,u16 fl,int i,const Cfg&c){ u8 h[12]={2,0,0,0,254,3,0,1}; m.begin(24,fl,q); m.raw(h,12); m.a32(15,254); m.a32(5,c.gw); m.a32(4,i); m.a32(7,c.ip); m.end(); }
static bool has_gw6(const Cfg&c){ u8 z=0; for(int i=0;i<16;i++)z|=c.gw6[i]; return z!=0; }
static void route6(Msg&m,const Nlh&q,u16 fl,int i,const Cfg&c){ if(!has_gw6(c))return; u8 h[12]={10,0,0,0,254,3,0,1}; m.begin(24,fl,q); m.raw(h,12); m.a32(15,254); m.attr(5,c.gw6,16); m.a32(4,i); m.end(); }
static void err(Msg&m,const Nlh&q,int e){ m.begin(2,0,q); m.raw(&e,4); m.raw(&q,16); m.end(); }
static void tell_link(int i){ Msg m; Nlh q={}; link(m,q,0,i,cfg()); tell_all(0,m.b,m.n); }
static void tell_addr_route(int i,bool on,const Cfg&c){
  Msg m; Nlh q={};
  if(c.ip)addr(m,q,on?20:21,0,i,c);
  if(c.has6)addr6(m,q,on?20:21,0,i,c);
  if(m.n)tell_all(0,m.b,m.n);
  if(on){
    Msg r;
    if(c.ip)route(r,q,0,i,c);
    if(c.has6&&has_gw6(c))route6(r,q,0,i,c);
    if(r.n)tell_all(0,r.b,r.n);
  }
}
static void link_up(int i,bool up){ if(turn(A->net.up,i,up))tell_link(i); }
static void addr_set(int i,bool on){ turn(A->net.addr,i,on); Msg m; Nlh q={}; addr(m,q,on?20:21,0,i,cfg()); tell_all(0,m.b,m.n); }
/// `msh -d` calls this when run/net or /dev/msh/net_ext changes: 同步推送链路、IPv4/IPv6 地址与有效默认路由变化，避免切网后应用层停留在旧状态。
void net_changed(){
  static u32 last_mask=~0u;
  static int last_act=0;
  static u64 last_sig=0;
  Cfg c=cfg();
  u64 sig=1469598103934665603ull;
  auto mix=[&](const void*p,u32 len){ const u8*s=(const u8*)p; for(u32 k=0;k<len;k++)sig=(sig^s[k])*1099511628211ull; };
  mix(&c.ip,4); mix(&c.prefix,4); mix(&c.gw,4); mix(&c.kind,4); mix(&c.has6,1); mix(c.ip6,16); mix(c.gw6,16); mix(&c.p6,4);
  u32 mask_now=0; for(int i=ETH;i<=RMNET;i++)if(carrier(i,c))mask_now|=1u<<i;
  int act=c.kind==2?WLAN:c.kind==3?RMNET:c.kind==1?ETH:0;
  // 确保活跃移动数据/有线网卡的 up 与 addr 位已置位，避免 getifaddrs/SIOCGIFFLAGS 读到 0x1002（无 UP/RUNNING）
  if(act==RMNET||act==ETH){ turn(A->net.up,act,true); if(c.ip)turn(A->net.addr,act,true); }
  if(last_mask!=mask_now){
    u32 diff=last_mask==~0u?0xeu:(last_mask^mask_now);
    last_mask=mask_now;
    for(int i=ETH;i<=RMNET;i++)if((diff>>i&1)&&(has(A->net.up,i)||i==act))tell_link(i);
  }
  if(last_sig!=sig){
    if(last_act&&last_act!=act&&has(A->net.addr,last_act))tell_addr_route(last_act,false,c);
    if(act&&carrier(act,c)&&has(A->net.addr,act))tell_addr_route(act,true,c);
    last_sig=sig; last_act=act;
  }
}
/// The kernel's news about devices (uevents), as far as the app tells any (the battery): `msh -d` gives what it writes into run/uevent to whoever listens; lines there, strings with a zero at the end on the way.
void uev_tell(){ static u64 last; char b[400]; memcpy(b,root,rootlen); memcpy(b+rootlen,"/../run/uevent",15); i64 f=sc(N_openat,-100,(u64)b,02000000); if(f<0)return; static char m[2048]; i64 n=sc(N_read,(u64)f,(u64)m,sizeof m); sc(N_close,(u64)f); if(n<=0)return;
  u64 h=1469598103934665603ull; for(i64 i=0;i<n;i++){ h=(h^(u8)m[i])*1099511628211ull; if(m[i]=='\n')m[i]=0; } if(h==last)return; last=h; tell_all(15,m,(u32)n); } // the same as before: another file of run has changed
/// HarmonyOS counts the traffic of each interface with a program in the kernel (bpf), which Android does not let an app have. Its table is played here, from what the app writes into /dev/msh/traffic:
/// a line per interface, its number and the packets and bytes that came and went. They are those of this app alone, so of all that runs in HarmonyOS. Other tables do not exist.
i64 net_bpf(int cmd,u32*a,u64 size){ static u64 ino; if(!a||size<32)return -EINVAL; u64 st[16]; auto same=[&](u32 fd){ return ino&&!sc(N_fstat,fd,(u64)st)&&st[1]==ino; };
  if(cmd==7){ const char*p=*(const char**)a,*q=p; if(!p)return -EFAULT; while(*q)q++; static const char w[]="/iface_stats_map"; if(q-p<16||memcmp(q-16,w,16))return -ENOENT; char b[400]; memcpy(b,root,rootlen); memcpy(b+rootlen,"/dev/msh/traffic",17); i64 f=sc(N_openat,-100,(u64)b,02000000); if(f>=0&&!sc(N_fstat,(u64)f,(u64)st))ino=st[1]; return f; }
  if((cmd!=1&&cmd!=4)||!same(a[0]))return -ENOSYS; char b[600]; i64 n=sc(N_pread,a[0],(u64)b,599,0); if(n<0)return n; b[n]=0; u64 v[5],*key=*(u64**)(a+2),*out=*(u64**)(a+4); int k=0; bool in=false,next=cmd==4&&!key; if(!out||(cmd==1&&!key))return -EFAULT; v[0]=0;
  for(i64 i=0;i<n;i++){ if(b[i]>='0'&&b[i]<='9'){ if(!in)v[k]=0; in=true; v[k]=v[k]*10+(u64)(b[i]-'0'); continue; } if(in&&k<4)k++; in=false; if(b[i]!='\n')continue; k=0; if(cmd==1){ if(v[0]==*key){ memcpy(out,v+1,32); return 0; } } else { if(next){ *out=v[0]; return 0; } if(v[0]==*key)next=true; } } return -ENOENT; }
static int asks(const Nlh*h,u32 l){ const u8*p=(const u8*)h; int i=0; if(l>=32)memcpy(&i,p+20,4); if(i)return i>=1&&i<=LAST?i:-1; for(u32 o=32;o+4<=l;){ u16 a[2]; memcpy(a,p+o,4); if(a[0]<4)break; if(a[1]==3&&o+a[0]<=l){ int k=byname((const char*)p+o+4); return k?k:-1; } o+=(a[0]+3)&~3u; } return ETH; }
static void answer(int proto,const Nlh*h,u32 l,Msg&m){ Nlh q=*h; if(!q.pid)q.pid=mypid(); if(proto==16){ err(m,q,-2); return; } if(proto)return; bool dump=(h->flags&0x300)==0x300; u16 fl=dump?2:0; int t=h->type; Cfg c=cfg();
  if(t==18){ if(dump)for(int i=1;i<=LAST;i++)link(m,q,fl,i,c); else { int i=asks(h,l); if(i<0){ err(m,q,-19); return; } link(m,q,fl,i,c); } }
  else if(t==22){ u8 fam=((const u8*)h)[16]; if(fam!=10){ addr(m,q,20,fl,LO,c); for(int i=2;i<=LAST;i++)if(has(A->net.addr,i)&&c.ip)addr(m,q,20,fl,i,c); } if(fam==0||fam==10){ addr6(m,q,20,fl,LO,c); int act=c.kind==2?WLAN:c.kind==3?RMNET:ETH; if(c.has6&&has(A->net.addr,act))addr6(m,q,20,fl,act,c); } }
  else if(t==26){ int i=c.kind==2?WLAN:c.kind==3?RMNET:ETH; u8 fam=((const u8*)h)[16]; bool sent=false; if(fam!=10&&c.ip&&has(A->net.addr,i)){ route(m,q,fl,i,c); sent=true; } if((fam==0||fam==10)&&c.has6&&has_gw6(c)&&has(A->net.addr,i)){ route6(m,q,fl,i,c); sent=true; } if(!sent&&!dump){ err(m,q,-101); return; } }
  else if(!dump){ if(t==20||t==21){ int i=0; if(l>=24)memcpy(&i,(const u8*)h+20,4); if(i>=2&&i<=LAST&&((const u8*)h)[16]==2)addr_set(i,t==20); } if(h->flags&4)err(m,q,0); return; }
  if(dump){ int z=0; m.begin(3,2,q); m.raw(&z,4); m.end(); } else if(h->flags&4)err(m,q,0); }
// ---- packets ---- the router's side of DHCP: whoever asks gets the address the phone already has; and the router's answer to "who are you" (ARP)
static u16 sum(const u8*p,int n){ u32 s=0; for(int i=0;i<n;i+=2)s+=p[i]|(u32)p[i+1]<<8; while(s>>16)s=(s&0xffff)+(s>>16); return (u16)~s; }
static void packet(int proto,const u8*b,u64 n){ Cfg c=cfg(); if(proto==ARP){ if(n<28||b[7]!=1||memcmp(b+24,&c.gw,4))return; u8 a[28]; memcpy(a,b,28); a[7]=2; Mac g={{2,0x6d,0x73,0x68,0,0xfe}}; memcpy(a+8,g.b,6); memcpy(a+14,&c.gw,4); memcpy(a+18,b+8,6); memcpy(a+24,b+14,4); tell_all(ARP,a,28); return; }
  if(proto!=IP||n<28+241||b[9]!=17||b[22]||b[23]!=67)return; const u8*q=b+28; int type=0; for(u64 o=240;o+2<n-28&&q[o]!=255;){ if(!q[o]){ o++; continue; } if(q[o]==53)type=q[o+2]; o+=2+q[o+1]; } if(type!=1&&type!=3)return;
  u8 a[28+300]; for(auto&z:a){ z=0; asm volatile(""); } u8*r=a+28; memcpy(r,q,8); r[0]=2; memcpy(r+10,q+10,2); memcpy(r+16,&c.ip,4); memcpy(r+20,&c.gw,4); memcpy(r+28,q+28,16); memcpy(r+236,q+236,4); u8*w=r+240; auto opt=[&](u8 t,const void*p,u8 l){ *w++=t; *w++=l; memcpy(w,p,l); w+=l; };
  u8 k=type==1?2:5; u32 m=mask(c.prefix),lease=__builtin_bswap32(30*86400); opt(53,&k,1); opt(54,&c.gw,4); opt(51,&lease,4); opt(1,&m,4); opt(3,&c.gw,4);
  if(c.dns2){ u32 ds[2]={c.dns,c.dns2}; opt(6,ds,8); } else opt(6,&c.dns,4);
  if(c.mtu>=576&&c.mtu<=9000&&c.mtu!=1500){ u16 mb=__builtin_bswap16((u16)c.mtu); opt(26,&mb,2); }
  *w=255;
  u16 l=sizeof a; a[0]=0x45; a[2]=l>>8; a[3]=(u8)l; a[8]=64; a[9]=17; memcpy(a+12,&c.gw,4); memcpy(a+16,&c.ip,4); u16 s=sum(a,20); memcpy(a+10,&s,2); a[21]=67; a[23]=68; l-=20; a[24]=l>>8; a[25]=(u8)l; tell_all(IP,a,sizeof a); }
static i64 asked(u64 fd,int proto,const u8*b,u64 n){ if(proto>=IP){ packet(proto,b,n); return (i64)n; } for(u64 o=0;o+16<=n;){ const Nlh*h=(const Nlh*)(b+o); if(h->len<16||o+h->len>n)break; Msg m; answer(proto,h,h->len,m); if(m.n){ Un u; u32 l=sizeof u; if(!sc(204,fd,(u64)&u,(u64)&l))sc(206,fd,(u64)m.b,m.n,0x40,(u64)&u,l); } o+=(h->len+3)&~3u; } return (i64)n; }
bool net_send(u64*x,i64&r){ int p=which(x[0]); if(p<0)return false; r=asked(x[0],p,(const u8*)x[1],x[2]); return true; }
bool net_sendmsg(u64*x,i64&r){ int p=which(x[0]); if(p<0)return false; u64*h=(u64*)x[1]; u64(*v)[2]=(u64(*)[2])h[2]; alignas(8) u8 b[4096]; u64 n=0; for(u64 i=0;i<h[3];i++){ if(n+v[i][1]>sizeof b){ r=-90; return true; } memcpy(b+n,(void*)v[i][0],v[i][1]); n+=v[i][1]; } r=asked(x[0],p,b,n); return true; }
bool net_bind(u64*x,bool conn,i64&r){ u32 id; if(!x[1])return false; u16 fam=*(u16*)x[1]; if(fam==2&&*(u16*)(x[1]+2)==(conn?0x4300:0x4400)){ r=conn?-101:0; return true; } if(fam!=16&&fam!=17)return false; int p=which(x[0],&id); if(p<0)return false; if(p>=IP){ if(p<=ARP)listen_on(p,id); r=0; return true; } if(!conn&&x[2]>=12&&((u32*)x[1])[2])listen_on(p,id); r=0; return true; }
bool net_opt(u64*x,i64&r){ if(x[1]==1&&(x[2]==36||x[2]==25||x[2]==62)){ r=0; return true; } if(x[1]==0&&x[2]==50){ r=0; return true; } if(x[1]==41&&x[2]==76){ r=0; return true; } if(x[1]==1&&x[2]==26&&which(x[0])>=IP){ r=0; return true; } if(x[1]!=270)return false; u32 id; int p=which(x[0],&id); if(p<0)return false; if(x[2]==1)listen_on(p,id); r=0; return true; } // 吞掉 SO_MARK/SO_BINDTODEVICE/SO_BINDTOIFINDEX/IP_UNICAST_IF/IPV6_UNICAST_IF，避免虚拟网卡索引传给宿主报错 EINVAL/ENODEV
void net_name(u64 a,u32*l,bool self){ if(!used||!a||!l)return; int p=ours((void*)a,*l); if(p<0||p>=IP)return; u32 o[3]={16,self?mypid():0,0}; memcpy((void*)a,o,12); *l=12; } // the sender is the kernel
// ---- ioctls ----
bool net_ioctl(u32 cmd,u64 arg,i64&r){ if(((cmd<0x8910||cmd>0x8946)&&cmd!=0x89f0)||!arg||!arena_have())return false; char*n=(char*)arg; u32*v=(u32*)(arg+16); if(cmd==0x8910&&*v>=2&&*v<=LAST){ const char*k=IF[*v]; memcpy(n,k,strlen(k)+1); r=0; return true; }
  if(cmd==0x8912){ // SIOCGIFCONF：返回 lo 与当前活跃/有地址的虚拟网卡 IPv4 列表，避免透传宿主拿到空列表或无关接口
    struct Ifc{ i32 len; i32 pad; u8* buf; }*c0=(Ifc*)arg; Cfg c=cfg();
    int cap=c0->buf&&c0->len>0?c0->len/40:4; if(cap>4)cap=4;
    int cnt=0;
    auto push=[&](int idx,u32 ip){ if(c0->buf&&cnt<cap){ u8*q=c0->buf+cnt*40; memset(q,0,40); memcpy(q,IF[idx],strlen(IF[idx])); *(u16*)(q+16)=2; memcpy(q+20,&ip,4); } cnt++; };
    push(LO,0x0100007f);
    if(c.ip)for(int i=ETH;i<=RMNET;i++)if(has(A->net.addr,i)||carrier(i,c))push(i,c.ip);
    c0->len=cnt*40; r=0; return true;
  }
  int i=byname(n); if(i<ETH)return false; Cfg c=cfg(); r=0; Mac a=mac(i);
  auto in=[&](u32 a){ if(!has(A->net.addr,i)){ r=-99; return; } v[0]=2; v[1]=a; v[2]=v[3]=0; };
  switch(cmd){ case 0x8913:{ bool on_c=carrier(i,c),up=has(A->net.up,i)||(on_c&&(i==ETH||i==RMNET)); *(u16*)v=!up?0x1002:on_c?0x1043:0x1003; break; } case 0x8914: link_up(i,*(u16*)v&1); break; case 0x8915: in(c.ip); break; case 0x8916: addr_set(i,v[1]!=0); break; case 0x8919: in(c.ip|~mask(c.prefix)); break; case 0x891b: in(mask(c.prefix)); break; case 0x8921: *v=(int)c.mtu; break; case 0x8927: *(u16*)v=1; memcpy((u8*)v+2,a.b,6); break; case 0x8933: *v=i; break;
    case 0x89f0: if(i==ETH)return false; if(turn(A->net.link,i,*v!=0))tell_link(i); break; // our own: the login part has or lost the network
    case 0x8946:{ u32*e=*(u32**)v; if(e&&*e==10)e[1]=carrier(i,c); else r=-95; break; } case 0x891a: case 0x891c: case 0x8922: case 0x8924: break; default: return false; } return true; }
// ---- 容器内真实 TCP LISTEN 监听表，供 /proc/net/tcp 与 /proc/net/tcp6 读取（Android SELinux 禁止普通应用读真实 /proc/net/tcp*）----
i64 dev_text(const char*s,int n); bool ours(i64 pid); bool other_proc(i64 pid);
static inline void put_str(char*b,int&n,int cap,const char*s){ while(*s&&n<cap-1)b[n++]=*s++; }
static inline void put_hex_u32(char*b,int&n,int cap,u32 v,int w){ static const char H[]="0123456789ABCDEF"; for(int i=w-1;i>=0&&n<cap-1;i--)b[n++]=H[(v>>(i*4))&15]; }
static inline void put_dec_pad(char*b,int&n,int cap,u32 v,int w){ char t[12]; int k=0; do t[k++]='0'+v%10; while(v/=10); while(k<w&&n<cap-1){ b[n++]=' '; w--; } while(k&&n<cap-1)b[n++]=t[--k]; }
static inline void put_dec(char*b,int&n,int cap,u32 v){ put_dec_pad(b,n,cap,v,0); }
void net_died_locked(u32 pid){ for(int i=0;i<64;i++)if(A->net.tcp[i].pid==pid)A->net.tcp[i].pid=0; }
void net_listen(u64 fd){
  if(!arena_have())return;
  int ty=0; u32 tl=4; if(sc(209,fd,1,3,(u64)&ty,(u64)&tl)||ty!=1)return; // 仅记录 SOCK_STREAM
  u8 sa[32]; memset(sa,0,sizeof sa); u32 sl=sizeof sa; if(sc(204,fd,(u64)sa,(u64)&sl)||sl<8)return;
  u16 fam=0; memcpy(&fam,sa,2); if(fam!=2&&fam!=10)return;
  if(fam==10&&sl<24)return;
  u16 port=(u16)(((u16)sa[2]<<8)|sa[3]); if(!port)return;
  TcpListen e={}; e.pid=mypid(); e.uid=ids.e; e.fam=fam; e.port=port;
  if(fam==2)memcpy(e.addr,sa+4,4); else memcpy(e.addr,sa+8,16);
  lock(A->l);
  int slot=-1;
  for(int i=0;i<64;i++){
    TcpListen&c=A->net.tcp[i];
    if(c.pid==e.pid&&c.fam==e.fam&&c.port==e.port&&!memcmp(c.addr,e.addr,fam==2?4:16)){ c=e; unlock(A->l); return; }
    if(!c.pid&&slot<0)slot=i;
  }
  if(slot<0)slot=(int)(e.port&63);
  A->net.tcp[slot]=e;
  unlock(A->l);
}
i64 net_proc_tcp(bool v6){
  TcpListen snap[64];
  lock(A->l); memcpy(snap,A->net.tcp,sizeof snap); unlock(A->l);
  char b[12288]; int n=0,sl=0;
  if(!v6)put_str(b,n,sizeof b,"  sl  local_address rem_address   st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode                                                     \n");
  else put_str(b,n,sizeof b,"  sl  local_address                         remote_address                        st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode\n");
  for(int i=0;i<64&&n+200<(int)sizeof b;i++){
    const TcpListen&e=snap[i]; if(!e.pid)continue;
    // 仅在明确 -ESRCH(-3) 或明确读取到不同可执行文件时回收，防止部分机型权限差异误删 hdcd 监听端口
    i64 kr=sc(129,e.pid,0);
    if(kr==-3||(kr==0&&other_proc(e.pid))){ lock(A->l); if(A->net.tcp[i].pid==e.pid&&A->net.tcp[i].port==e.port)A->net.tcp[i].pid=0; unlock(A->l); continue; }
    bool is_v4_mapped=false,is_any_v6=false;
    u32 mapped_v4=0;
    if(e.fam==10){
      u8 z=0; for(int k=0;k<16;k++)z|=e.addr[k]; is_any_v6=(z==0);
      u8 m=0; for(int k=0;k<10;k++)m|=e.addr[k];
      if(!m&&e.addr[10]==0xff&&e.addr[11]==0xff){ is_v4_mapped=true; memcpy(&mapped_v4,e.addr+12,4); }
    }
    if(v6){ if(e.fam!=10)continue; }
    else { if(e.fam!=2&&!is_any_v6&&!is_v4_mapped)continue; }
    put_dec_pad(b,n,sizeof b,(u32)sl++,4); put_str(b,n,sizeof b,": ");
    if(!v6){
      u32 a=0; if(e.fam==2)memcpy(&a,e.addr,4); else if(is_v4_mapped)a=mapped_v4;
      put_hex_u32(b,n,sizeof b,a,8); b[n++]=':'; put_hex_u32(b,n,sizeof b,e.port,4);
      put_str(b,n,sizeof b," 00000000:0000 0A 00000000:00000000 00:00000000 00000000 ");
    } else {
      for(int w=0;w<4;w++){ u32 a; memcpy(&a,e.addr+w*4,4); put_hex_u32(b,n,sizeof b,a,8); }
      b[n++]=':'; put_hex_u32(b,n,sizeof b,e.port,4);
      put_str(b,n,sizeof b," 00000000000000000000000000000000:0000 0A 00000000:00000000 00:00000000 00000000 ");
    }
    put_dec_pad(b,n,sizeof b,e.uid,5); put_str(b,n,sizeof b,"        0 "); put_dec(b,n,sizeof b,(u32)(i+1));
    put_str(b,n,sizeof b," 1 0000000000000000 100 0 0 10 0\n");
  }
  return dev_text(b,n);
}
static inline void put_hex_byte(char*b,int&n,int cap,u8 v){ static const char H[]="0123456789abcdef"; if(n+2<cap){ b[n++]=H[v>>4]; b[n++]=H[v&15]; } }
static inline void put_ipv4_dec(char*b,int&n,int cap,u32 v){ for(int k=0;k<4;k++){ if(k&&n<cap-1)b[n++]='.'; put_dec(b,n,cap,(v>>(k*8))&255); } }
static inline int active_if(const Cfg&c){ return c.kind==2?WLAN:c.kind==3?RMNET:c.kind==1?ETH:0; }
// 读取 /dev/msh/traffic 统计：idx 2=eth0, 3=wlan0, 4=rmnet0
static void read_traffic(u64 s[5][4]){
  memset(s,0,5*4*sizeof(u64));
  char p[400]; memcpy(p,root,rootlen); memcpy(p+rootlen,"/dev/msh/traffic",17);
  i64 f=sc(N_openat,-100,(u64)p,02000000); if(f<0)return;
  char b[600]; i64 len=sc(N_read,f,(u64)b,sizeof b-1); sc(N_close,f); if(len<=0)return; b[len]=0;
  for(char*l=b;*l;){
    u64 v[5]={}; int k=0; bool in=false;
    for(;*l&&*l!='\n';l++){ if(*l>='0'&&*l<='9'){ v[k]=v[k]*10+(u64)(*l-'0'); in=true; } else if(in){ if(++k>=5)break; in=false; } }
    if(*l=='\n')l++;
    if(v[0]>=2&&v[0]<=4)for(int j=0;j<4;j++)s[v[0]][j]=v[j+1];
  }
}
static i64 net_proc_dev(){
  u64 s[5][4]; read_traffic(s);
  char b[2048]; int n=0;
  put_str(b,n,sizeof b,"Inter-|   Receive                                                |  Transmit\n");
  put_str(b,n,sizeof b," face |bytes    packets errs drop fifo frame compressed multicast|bytes    packets errs drop fifo colls carrier compressed\n");
  for(int i=1;i<=LAST;i++){
    int l=strlen(IF[i]); for(int k=0;k<6-l&&n<(int)sizeof b-1;k++)b[n++]=' ';
    put_str(b,n,sizeof b,IF[i]); put_str(b,n,sizeof b,": ");
    u64 rp=s[i][0],rb=s[i][1],tp=s[i][2],tb=s[i][3];
    put_dec(b,n,sizeof b,(u32)rb); b[n++]=' '; put_dec(b,n,sizeof b,(u32)rp);
    put_str(b,n,sizeof b,"    0    0    0     0          0         0 ");
    put_dec(b,n,sizeof b,(u32)tb); b[n++]=' '; put_dec(b,n,sizeof b,(u32)tp);
    put_str(b,n,sizeof b,"    0    0    0     0       0          0\n");
  }
  return dev_text(b,n);
}
static i64 net_proc_route(){
  Cfg c=cfg(); int act=active_if(c);
  char b[1024]; int n=0;
  put_str(b,n,sizeof b,"Iface\tDestination\tGateway \tFlags\tRefCnt\tUse\tMetric\tMask\t\tMTU\tWindow\tIRTT                                                       \n");
  if(act&&c.ip){
    put_str(b,n,sizeof b,IF[act]); put_str(b,n,sizeof b,"\t00000000\t");
    put_hex_u32(b,n,sizeof b,c.gw,8);
    put_str(b,n,sizeof b,"\t0003\t0\t0\t0\t00000000\t");
    put_dec(b,n,sizeof b,c.mtu); put_str(b,n,sizeof b,"\t0\t0\n");
    u32 netmask=mask(c.prefix),subnet=c.ip&netmask;
    put_str(b,n,sizeof b,IF[act]); b[n++]='\t';
    put_hex_u32(b,n,sizeof b,subnet,8);
    put_str(b,n,sizeof b,"\t00000000\t0001\t0\t0\t0\t");
    put_hex_u32(b,n,sizeof b,netmask,8); b[n++]='\t';
    put_dec(b,n,sizeof b,c.mtu); put_str(b,n,sizeof b,"\t0\t0\n");
  }
  return dev_text(b,n);
}
static i64 net_proc_if_inet6(){
  Cfg c=cfg(); int act=active_if(c);
  char b[512]; int n=0;
  put_str(b,n,sizeof b,"00000000000000000000000000000001 01 80 10 80       lo\n");
  if(act&&c.has6){
    for(int k=0;k<16;k++)put_hex_byte(b,n,sizeof b,c.ip6[k]);
    b[n++]=' '; put_hex_byte(b,n,sizeof b,(u8)act);
    b[n++]=' '; put_hex_byte(b,n,sizeof b,(u8)(c.p6>128?64:c.p6));
    put_str(b,n,sizeof b," 00 80   "); put_str(b,n,sizeof b,IF[act]); b[n++]='\n';
  }
  return dev_text(b,n);
}
static i64 net_proc_ipv6_route(){
  Cfg c=cfg(); int act=active_if(c);
  char b[768]; int n=0;
  put_str(b,n,sizeof b,"00000000000000000000000000000001 80 00000000000000000000000000000000 00 00000000000000000000000000000000 ffffffff 00000001 00000000 00200200       lo\n");
  if(act&&c.has6&&has_gw6(c)){
    put_str(b,n,sizeof b,"00000000000000000000000000000000 00 00000000000000000000000000000000 00 ");
    for(int k=0;k<16;k++)put_hex_byte(b,n,sizeof b,c.gw6[k]);
    put_str(b,n,sizeof b," 00000400 00000001 00000000 00000003   "); put_str(b,n,sizeof b,IF[act]); b[n++]='\n';
  }
  return dev_text(b,n);
}
static i64 net_proc_udp(bool v6){
  const char*h=v6?"  sl  local_address                         remote_address                        st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode ref pointer drops\n"
                 :"   sl  local_address rem_address   st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode ref pointer drops\n";
  return dev_text(h,strlen(h));
}
static i64 net_proc_arp(){
  Cfg c=cfg(); int act=active_if(c);
  char b[512]; int n=0;
  put_str(b,n,sizeof b,"IP address       HW type     Flags       HW address            Mask     Device\n");
  if(act&&c.gw){
    put_ipv4_dec(b,n,sizeof b,c.gw);
    put_str(b,n,sizeof b," 0x1         0x2         02:6d:73:68:00:fe     *        ");
    put_str(b,n,sizeof b,IF[act]); b[n++]='\n';
  }
  return dev_text(b,n);
}
static i64 net_proc_wireless(){
  Cfg c=cfg();
  char b[512]; int n=0;
  put_str(b,n,sizeof b,"Inter-| sta-|   Quality        |   Discarded packets               | Missed | WE\n");
  put_str(b,n,sizeof b," face | tus | link level noise |  nwid  crypt   frag  retry   misc | beacon | 22\n");
  if(c.kind==2)put_str(b,n,sizeof b," wlan0: 0000   70.  -50.  -95.        0      0      0      0      0        0\n");
  return dev_text(b,n);
}
// 虚拟化 /proc/net/* 与 /proc/self/net/*，避免 Android SELinux 返回 Permission denied 导致网络库误判无网
i64 net_proc_open(const char*name,bool&matched){
  matched=true;
  if(eq(name,"tcp"))return net_proc_tcp(false);
  if(eq(name,"tcp6"))return net_proc_tcp(true);
  if(eq(name,"dev"))return net_proc_dev();
  if(eq(name,"route"))return net_proc_route();
  if(eq(name,"if_inet6"))return net_proc_if_inet6();
  if(eq(name,"ipv6_route"))return net_proc_ipv6_route();
  if(eq(name,"udp"))return net_proc_udp(false);
  if(eq(name,"udp6"))return net_proc_udp(true);
  if(eq(name,"arp"))return net_proc_arp();
  if(eq(name,"wireless"))return net_proc_wireless();
  matched=false; return -ENOENT;
}
