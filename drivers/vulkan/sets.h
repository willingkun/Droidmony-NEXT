// The calls that bound descriptor sets, as far as they still count: each one kept is the last for at least one set, so there are never more calls than sets.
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
  // What has to be bound again after somebody else used this set: its last call, and those after it that share sets with it
  template<class F> void again(unsigned set,F bind)const{ int i=n-1; while(i>=0&&!(c[i].mask()>>set&1))i--; if(i>=0)for(;i<n;i++)bind(c[i]); }
};
