// Runs a neural network from a HarmonyOS model file (.om) on the CPU. Its steps, their sizes and the places of the weights are read from the file; a file with unknown steps is refused.
#pragma once
#include <fcntl.h>
#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>
namespace om {
typedef unsigned char u8; typedef unsigned short u16; typedef unsigned int u32; typedef unsigned long long u64;
struct File { const u8*p=nullptr; size_t n=0; bool open(const char*path){ shut(); int f=::open(path,O_RDONLY|O_CLOEXEC); if(f<0)return false; struct stat q; if(!fstat(f,&q)&&q.st_size>0){ void*m=mmap(nullptr,(size_t)q.st_size,PROT_READ,MAP_PRIVATE,f,0); if(m!=MAP_FAILED){ p=(const u8*)m; n=(size_t)q.st_size; } } close(f); return p; } void shut(){ if(p)munmap((void*)p,n); p=nullptr; n=0; } File(){} ~File(){ shut(); } File(const File&)=delete; };
// ---- protocol buffers ----
struct Str { const u8*p=nullptr; size_t n=0; bool is(const char*s)const{ return n==strlen(s)&&!memcmp(p,s,n); } bool operator==(const Str&o)const{ return n==o.n&&!memcmp(p,o.p,n); } };
struct Msg { const u8*p,*e; int no=0; u64 v=0; Str s; bool bad=false; explicit Msg(Str m):p(m.p),e(m.p+m.n){}
  bool num(u64&r){ r=0; for(int k=0;k<64&&p<e;k+=7){ const u8 c=*p++; r|=(u64)(c&127)<<k; if(c<128)return true; } return !(bad=true); }
  bool next(){ if(p>=e||bad)return false; u64 t; if(!num(t))return false; no=(int)(t>>3); s={}; v=0; switch(t&7){ case 0:return num(v); case 1:case 5:{ const size_t k=(t&7)==1?8:4; if((size_t)(e-p)<k)return !(bad=true); memcpy(&v,p,k); p+=k; return true; } case 2:{ u64 n; if(!num(n)||n>(u64)(e-p))return !(bad=true); s={p,(size_t)n}; p+=n; return true; } } return !(bad=true); } };
static Str part(Str m,int no){ Msg q(m); while(q.next())if(q.no==no&&q.s.p)return q.s; return {}; }
static u64 number(Str m,int no,u64 none=0){ Msg q(m); while(q.next())if(q.no==no&&!q.s.p)return q.v; return none; }
static Str attr(Str op,const char*name){ Msg q(op); while(q.next())if(q.no==10&&part(q.s,1).is(name))return part(q.s,2); return {}; }
static int list(Str packed,int*o,int max){ Msg q(packed); int n=0; while(q.p<q.e){ u64 v; if(!q.num(v)||n==max)return -1; o[n++]=(int)v; } return n; }
static int ints(Str a,int*o,int max){ return list(part(part(a,1),3),o,max); }
// a tensor's description: 3 its sizes, 4 how it lies in memory, 11 its bytes, 18 where it begins in the weights
struct Shape { int d[4]={1,1,1,1}; bool read(Str desc){ int v[5]; const int n=list(part(part(desc,3),1),v,5); if(n<0||n>4)return false; for(int i=0;i<4;i++)d[i]=1; for(int i=0;i<n;i++){ if(v[i]<1||v[i]>1<<20)return false; d[4-n+i]=v[i]; } return true; } };
// ---- pictures and numbers on their way ----
struct Vol { int c=0,h=0,w=0; float*v=nullptr; bool make(int C,int H,int W){ drop(); c=C; h=H; w=W; v=(float*)calloc((size_t)C*H*W,4); return v; } void drop(){ free(v); v=nullptr; } size_t n()const{ return (size_t)c*h*w; } float*at(int k)const{ return v+(size_t)k*h*w; } bool zero()const{ for(size_t i=0;i<n();i++)if(v[i]!=0)return false; return true; } Vol(){} ~Vol(){ drop(); } Vol(const Vol&)=delete; };
static float half(const u8*p){ __fp16 x; memcpy(&x,p,2); return x; }
enum Kind { NONE,PIC,ZERO,CONST,CONV,CONCAT,ADD,MUL,SUB,SIGMOID,MATMUL };
struct Op { Kind kind=NONE; Str name,layout; int in[4]={-1,-1,-1,-1},step=1,pad=0,last=-1; bool relu=false,after=false; Shape sh; const u8*data=nullptr; size_t size=0; float*full=nullptr; };
struct Net { enum { MAX=256,STRIP=256 }; File file; Op op[MAX]; int n=0,out=-1,pic=-1,iw=0,ih=0; Vol v[MAX];
  void clear(){ for(int i=0;i<MAX;i++){ free(op[i].full); op[i]=Op(); v[i].drop(); } n=0; out=pic=-1; iw=ih=0; file.shut(); } ~Net(){ clear(); }
  bool load(const char*path){ clear(); if(file.open(path)&&read())return true; clear(); return false; }
private:
  // The file: a head, then its parts, each with kind, place and length; 0 is the description, 1 the weights
  bool read(){ static const u32 HEAD=0x100; if(file.n<HEAD+8||memcmp(file.p,"IMOD",4))return false; u32 parts; memcpy(&parts,file.p+HEAD,4); if(!parts||parts>16||file.n<HEAD+4+parts*12)return false; const size_t from=HEAD+4+parts*12; Str text,weights; for(u32 i=0;i<parts;i++){ u32 q[3]; memcpy(q,file.p+HEAD+4+i*12,12); if(q[1]>file.n-from||q[2]>file.n-from-q[1])return false; if(q[0]==0)text={file.p+from+q[1],q[2]}; if(q[0]==1)weights={file.p+from+q[1],q[2]}; }
    const Str all=part(text,7); if(!all.p||!weights.p)return false; Str g=all; { Msg q(all); while(q.next())if(q.no==6){ const Str s=part(attr(q.s,"subgraph"),7); if(s.p){ g=s; break; } } }
    struct In { Str s[4]; int n=0; }*in=(In*)calloc(MAX,sizeof(In)); /* no C++ library here */ bool ok=in; { Msg q(g); while(ok&&q.next())if(q.no==6)ok=step(q.s,weights,in[n<MAX?n:0].s,in[n<MAX?n:0].n); ok=ok&&!q.bad&&n; } for(int i=0;ok&&i<n;i++)ok=link(i,in[i].s,in[i].n); free(in); if(!ok||out<0||pic<0)return false;
    for(int i=0;i<n;i++)for(int k:op[i].in)if(k>=0)op[k].last=i; op[out].last=n; return true; }
  struct Name { Str n; int k; }; static Name split(Str s){ size_t i=s.n; while(i&&s.p[i-1]!=':')i--; int k=0; for(size_t j=i;j<s.n;j++)k=k*10+(s.p[j]-'0'); return {{s.p,i?i-1:s.n},i?k:0}; }
  // One step. Each result of Data becomes a step of its own; the one with three colours is the picture, the others stay 0
  bool step(Str m,Str weights,Str*in,int&nin){ const Str type=part(m,2); if(n>=MAX-8)return false; if(type.is("Data")){ Msg q(m); while(q.next())if(q.no==34){ Op&o=op[n]; o.name=part(m,1); o.kind=ZERO; if(!o.sh.read(q.s)||n>=MAX-8)return false; if(o.sh.d[1]==3&&o.sh.d[2]>1&&o.sh.d[3]>1&&pic<0){ o.kind=PIC; pic=n; ih=o.sh.d[2]; iw=o.sh.d[3]; } n++; } return true; }
    Op&o=op[n]; o.name=part(m,1); o.kind=NONE; Msg q(m); while(q.next())if(q.no==5&&nin<4)in[nin++]=q.s; const Str res=part(m,34); if(res.p&&!o.sh.read(res))return false;
    if(type.is("Const")){ const Str t=part(attr(m,"value"),12),d=part(t,1); if(!o.sh.read(d))return false; o.kind=CONST; o.layout=part(d,4); o.size=(size_t)number(d,11); const Str own=part(t,2); if(own.p){ o.data=own.p; o.size=own.n; } else { const u64 at=number(d,18); if(at>weights.n||o.size>weights.n-at)return false; o.data=weights.p+at; } }
    else if(type.is("Convolution")){ int s[2],p[4],d[2]; if(ints(attr(m,"strides"),s,2)!=2||ints(attr(m,"pads"),p,4)!=4||ints(attr(m,"dilations"),d,2)!=2||s[0]!=s[1]||s[0]<1||s[0]>2||p[0]!=p[1]||p[0]!=p[2]||p[0]!=p[3]||d[0]!=1||d[1]!=1||number(attr(m,"groups"),3,1)!=1)return false; o.kind=CONV; o.step=s[0]; o.pad=p[0]; o.relu=number(attr(m,"relu_flag"),5); o.after=number(attr(m,"eltwise_fusion_relu_flag"),5); if(number(attr(m,"eltwise_mode"),3,1)!=1)return false; }
    else if(type.is("ConcatD")){ if(number(attr(m,"concat_dim"),3)!=1)return false; o.kind=CONCAT; } else if(type.is("Add"))o.kind=ADD; else if(type.is("Mul"))o.kind=MUL; else if(type.is("Sub"))o.kind=SUB; else if(type.is("BatchMatMulV2"))o.kind=MATMUL;
    else if(type.is("Activation")){ if(number(attr(m,"mode"),3)!=0)return false; o.kind=SIGMOID; }
    else if(!type.is("TransData")&&!type.is("CastT")&&!type.is("Aipp")&&!type.is("Reshape")&&!type.is("NetOutput"))return false; /* these only hand on */ else if(type.is("NetOutput"))out=n;
    n++; return true; }
  int find(Str s){ const Name q=split(s); for(int i=0,k=q.k;i<n;i++)if(op[i].name==q.n){ if((op[i].kind==PIC||op[i].kind==ZERO)&&k--)continue; for(int j=0;j<n&&op[i].kind==NONE;j++){ if(op[i].in[0]<0)return -1; i=op[i].in[0]; } return i; } return -1; }
  bool link(int i,Str*s,int k){ Op&o=op[i]; if(o.kind==PIC||o.kind==ZERO||o.kind==CONST)return true; for(int j=0;j<k;j++)if(s[j].n){ o.in[j]=find(s[j]); if(o.in[j]<0||(o.in[j]>=i&&op[o.in[j]].kind!=CONST))return false; if(o.kind==NONE)break; } if(o.in[0]<0)return false; if(i==out){ out=o.in[0]; return true; }
    if(o.kind==CONV||o.kind==MATMUL){ if(o.in[1]<0||o.in[2]<0)return false; Op&w=op[o.in[1]],&b=op[o.in[2]]; if(w.kind!=CONST||b.kind!=CONST)return false; const int*d=w.sh.d;
      if(o.kind==CONV){ if(d[2]!=d[3]||b.size<(size_t)d[0]*2||(w.layout.is("FRACTAL_Z")&&w.size<(size_t)((d[1]+15)/16)*d[2]*d[3]*((d[0]+15)/16)*512))return false; }
      else { const size_t F=(size_t)d[2],R=(size_t)d[3],T=(size_t)o.sh.d[3]; if(!w.layout.is("FRACTAL_NZ")||F%16||R%16||T>R||w.size<F*R*2||b.size<T*2)return false; if(!w.full){ w.full=(float*)malloc(F*T*4); if(!w.full)return false; /* it lies in strips of 256 results, in them blocks of 16x16 */ for(size_t j=0;j<T;j++){ const size_t a=j/STRIP,wide=(a+1)*STRIP<=R?STRIP/16:R%STRIP/16; for(size_t f=0;f<F;f++)w.full[j*F+f]=half(w.data+2*(a*STRIP*F+(f/16*wide+j/16%(STRIP/16))*256+j%16*16+f%16)); } } } }
    return true; }
  bool conv(const Op&o,const Vol&a,const Vol*add,Vol&to){ const Op&w=op[o.in[1]],&b=op[o.in[2]]; const int out=w.sh.d[0],in=w.sh.d[1],k=w.sh.d[2],p=o.pad,s=o.step; if(a.c!=in||a.h+2*p<k||a.w+2*p<k||!to.make(out,(a.h+2*p-k)/s+1,(a.w+2*p-k)/s+1))return false; const bool none=a.zero(); if(!none&&!w.layout.is("FRACTAL_Z"))return false; if(add&&(add->c!=to.c||add->h!=to.h||add->w!=to.w))return false;
    for(int n=0;n<out;n++){ float*d=to.at(n); for(int m=0;m<in&&!none;m++){ const float*z=a.at(m); for(int y=0;y<k;y++)for(int x=0;x<k;x++){ const float g=half(w.data+2*(((((size_t)(m/16)*k+y)*k+x)*((out+15)/16)+n/16)*256+n%16*16+m%16)); const int x0=x<p?(p-x+s-1)/s:0; int x1=(a.w-1+p-x)/s+1; if(x1>to.w)x1=to.w;
          for(int oy=0;oy<to.h;oy++){ const int sy=oy*s+y-p; if(sy<0||sy>=a.h)continue; const float*r=z+(size_t)sy*a.w+x-p; float*e=d+(size_t)oy*to.w; if(s==1)for(int i=x0;i<x1;i++)e[i]+=g*r[i]; else for(int i=x0;i<x1;i++)e[i]+=g*r[2*i]; } } }
      const float g=half(b.data+2*n); const float*z=add?add->at(n):nullptr; for(int i=0;i<to.h*to.w;i++){ float f=d[i]+g; if(o.relu&&f<0)f=0; if(z){ f+=z[i]; if(o.after&&f<0)f=0; } d[i]=f; } } return true; }
  bool number_of(int i,size_t k,float&f)const{ const Op&o=op[i]; if(o.size<2*(k+1)&&o.size/2!=1)return false; f=half(o.data+(o.sh.d[0]*o.sh.d[1]*o.sh.d[2]*o.sh.d[3]==1?0:2*k)); return true; }
  // two of the same size, or one value for each plane, or one for all
  bool both(const Op&o,Vol&to){ const Vol&a=v[o.in[0]]; if(o.in[1]<0||!a.v||!to.make(a.c,a.h,a.w))return false; const bool fix=op[o.in[1]].kind==CONST; const Vol&b=v[o.in[1]]; float one=0; if(fix){ const int*d=op[o.in[1]].sh.d; if(d[0]*d[1]*d[2]*d[3]!=1||!number_of(o.in[1],0,one))return false; } else if(!b.v||(b.n()!=a.n()&&(b.c!=a.c||b.h!=1||b.w!=1)))return false; const size_t area=(size_t)a.h*a.w; for(size_t i=0;i<a.n();i++){ const float x=a.v[i],y=fix?one:b.n()==a.n()?b.v[i]:b.v[i/area]; to.v[i]=o.kind==ADD?x+y:o.kind==MUL?x*y:x-y; } return true; }
public:
  // rgb: three planes of iw x ih, 0 to 1. to: as many numbers as the network gives, which have to be want
  bool run(const float*rgb,float*to,size_t want){ if(out<0)return false; bool ok=true; for(int i=0;i<n&&ok;i++){ const Op&o=op[i]; if(o.last<0&&i!=out)continue; Vol&r=v[i]; const Vol*a=o.in[0]>=0?&v[o.in[0]]:nullptr; switch(o.kind){ case NONE: case CONST: break; case PIC: case ZERO: ok=r.make(o.sh.d[1],o.sh.d[2],o.sh.d[3]); if(ok&&o.kind==PIC)memcpy(r.v,rgb,r.n()*4); break;
        case CONV: ok=a->v&&conv(o,*a,o.in[3]>=0?&v[o.in[3]]:nullptr,r); break; case ADD: case MUL: case SUB: ok=both(o,r); break; case SIGMOID: ok=a->v&&r.make(a->c,a->h,a->w); if(ok)for(size_t k=0;k<r.n();k++)r.v[k]=1/(1+expf(-a->v[k])); break;
        case CONCAT:{ int c=0; for(int k:o.in)if(k>=0){ ok=ok&&v[k].v&&v[k].h==a->h&&v[k].w==a->w; c+=v[k].c; } ok=ok&&r.make(c,a->h,a->w); size_t at=0; for(int k:o.in)if(ok&&k>=0){ memcpy(r.v+at,v[k].v,v[k].n()*4); at+=v[k].n(); } break; }
        case MATMUL:{ const Op&w=op[o.in[1]],&b=op[o.in[2]]; const size_t F=(size_t)w.sh.d[2],T=(size_t)o.sh.d[3],rows=a->n()/F; ok=a->v&&rows&&a->n()%F==0&&r.make(1,(int)rows,(int)T); for(size_t y=0;ok&&y<rows;y++)for(size_t j=0;j<T;j++){ float s=half(b.data+2*j); const float*m=w.full+j*F,*x=a->v+y*F; for(size_t f=0;f<F;f++)s+=m[f]*x[f]; r.v[y*T+j]=s; } break; } }
      for(int k:o.in)if(k>=0&&op[k].last==i)v[k].drop(); }
    ok=ok&&v[out].v&&v[out].n()==want; if(ok)memcpy(to,v[out].v,want*4); for(auto&q:v)q.drop(); return ok; } };
}
