#include "../native/rotation.h"
#include <cassert>

static void check(ARect a,ARect b){ assert(a.l==b.l&&a.t==b.t&&a.r==b.r&&a.b==b.b); }

int main(){
  Viewport v;
  const ARect panel={0,0,1200,2672},part={10,20,110,220};
  const ARect expected[]={part,{20,1090,220,1190},{1090,2452,1190,2652},{2452,10,2652,110}};
  const int transform[]={0,7,3,4};
  for(int r=0;r<4;r++){
    int w=r&1?2672:1200,h=r&1?1200:2672;
    v.fit(1200,2672,w,h,r);
    assert(v.turned(0)==transform[r]);
    check(v.place(panel),{0,0,w,h});
    check(v.place(part),expected[r]);
  }
  // a page on its side on an upright surface is turned by Android; on a surface turned the same way it needs no turn
  v.fit(1200,2672,1200,2672,0);
  assert(v.turned(1)==4&&v.turned(2)==3&&v.turned(3)==7);
  v.fit(1200,2672,2672,1200,1);
  assert(v.turned(1)==0);
  v.fit(1200,2672,2672,1200,3);
  assert(v.turned(3)==0);
  // the left upper corner of a turned picture was the left lower one, the right lower one or the right upper one
  const float corner[][2]={{0,0},{0,1},{1,1},{1,0}};
  for(int q=0;q<4;q++){ float x=0,y=0; unturn(q,x,y); assert(x==corner[q][0]&&y==corner[q][1]); }
  v.fit(1200,2672,1336,801,1);
  check(v.place(panel),{0,101,1336,701});
  check(v.place(part),{10,646,110,696});
  v.fit(1200,2672,999,1000,0);
  check(v.place(panel),{275,0,724,1000});
  assert(v.place({0,0,399,2672}).r==v.place({399,0,1200,2672}).l);
  v.fit(2560,1440,1280,720,0);
  check(v.place({0,0,2560,1440}),{0,0,1280,720});
}
