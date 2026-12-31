// 记录并恢复被低描述符上限设备（set 3，如 Adreno 6xx）的模糊管线覆盖的描述符集绑定（来自上游 #155）。
#pragma once
#include <string.h>
template<class Layout,class Set> struct Binds {
  static constexpr unsigned SETS=5,OFFSETS=32;
  struct Call { Layout l; unsigned first,n,noff; Set s[SETS]; unsigned off[OFFSETS]; unsigned mask()const{ return ((1u<<n)-1)<<first; } };
  int n; Call c[SETS];
  void add(Layout l,unsigned first,unsigned count,const Set*s,unsigned noff,const unsigned*off){
    if(!count||count>SETS||first>SETS-count)return;
    unsigned newer=((1u<<count)-1)<<first;
    if(noff>OFFSETS){ int k=0; for(int i=0;i<n;i++)if(!(c[i].mask()&newer)){ if(k!=i)c[k]=c[i]; k++; } n=k; return; }
    bool live[SETS]; int k=0;
    for(int i=n;i--;){ live[i]=c[i].mask()&~newer; newer|=c[i].mask(); }
    for(int i=0;i<n;i++)if(live[i]){ if(k!=i)c[k]=c[i]; k++; }
    Call&o=c[k]; n=k+1; o.l=l; o.first=first; o.n=count; o.noff=noff; memcpy(o.s,s,count*sizeof *s); if(noff)memcpy(o.off,off,noff*sizeof *off);
  }
  // 需要恢复该集合时，按顺序重新绑定它最后一次绑定以及后续与它共享集合的绑定。
  template<class F> void again(unsigned set,F bind)const{ int i=n-1; while(i>=0&&!(c[i].mask()>>set&1))i--; if(i>=0)for(;i<n;i++)bind(c[i]); }
  // 完整恢复全部仍有效的图形描述符集绑定（用于模糊管线因 set 0..4 layout 不兼容作废已有绑定后）。
  template<class F> void all(F bind)const{ for(int i=0;i<n;i++)bind(c[i]); }
};
