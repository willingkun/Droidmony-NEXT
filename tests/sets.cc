// The descriptor sets that the blur puts back (drivers/vulkan/sets.h). On the computer: c++ -std=c++20 -o /tmp/sets tests/sets.cc && /tmp/sets
#include <cstdio>
#include <cstdlib>
#include "../drivers/vulkan/sets.h"
typedef Binds<int,int> B;
struct State { int set[B::SETS]={},layout[B::SETS]={},off[B::SETS]={};
  void bind(int l,unsigned first,unsigned n,const int*s,unsigned noff,const unsigned*off){ for(unsigned i=0;i<n;i++){ set[first+i]=s[i]; layout[first+i]=l; this->off[first+i]=noff?(int)off[i%noff]:-1; } }
  bool operator==(const State&)const=default; };
static int bad; static void is(bool ok,const char*what){ if(!ok){ printf("wrong: %s\n",what); bad++; } }
int main(){
  srand(1);
  for(int round=0;round<200000;round++){ B b={}; State want; int calls=rand()%24;
    for(int i=0;i<calls;i++){ unsigned first=rand()%B::SETS,n=1+rand()%(B::SETS-first),noff=rand()%4; int s[B::SETS]; unsigned off[4]; for(int&x:s)x=1+rand(); for(auto&x:off)x=rand();
      want.bind(i+1,first,n,s,noff,off); b.add(i+1,first,n,s,noff,off); is(b.n<=(int)B::SETS,"more calls than sets"); }
    for(unsigned set=0;set<B::SETS;set++){ State got=want; if(want.layout[set]){ got.set[set]=-7; got.layout[set]=-7; got.off[set]=-7; } bool any=false;
      b.again(set,[&](const B::Call&c){ any=true; got.bind(c.l,c.first,c.n,c.s,c.noff,c.off); }); is(got==want,"not as it was before"); is(any==(want.layout[set]!=0),"bound without a need"); }
    if(bad)break; }
  B b={}; int s[8]={1,2,3,4,5,6,7,8}; unsigned off[40]={}; b.add(1,3,3,s,0,off); b.add(1,0,8,s,0,off); b.add(1,0,1,s,40,off); b.add(1,~0u,1,s,0,off); b.add(1,0,0,s,0,off); is(!b.n,"a call that does not fit");
  b.add(1,0,2,s,0,off); b.add(2,2,2,s+2,0,off); b.add(3,3,1,s+3,40,off); bool hit=false; b.again(3,[&](const B::Call&){ hit=true; }); is(!hit,"stale bind kept after overflow"); int kept=0; b.again(0,[&](const B::Call&){ kept++; }); is(kept==1,"unrelated set dropped on overflow");
  puts(bad?"FAILED":"sets: ok"); return bad!=0; }
