// The length of a picture's rows by its use (protocol/disp.h). On the computer: c++ -std=c++20 -o /tmp/rows tests/rows.cc && /tmp/rows
#include <cstdio>
#include "../protocol/disp.h"
enum : u64 { READ=1, WRITE=2, DMA=8, CACHE=32, FB=64, RENDER=256, TEXTURE=512, COMPOSER=1024 };
static u32 row(u32 w,u64 usage){ return d_plain(usage)?d_tight(w*4,4):d_row(w*4,4); }
static int bad; static void is(bool ok,const char*what,u32 w){ if(!ok){ printf("wrong: %s, %u wide\n",what,w); bad++; } }
int main(){
  const u64 snapshot=READ|RENDER|TEXTURE|DMA|CACHE, copy=READ|WRITE|DMA|CACHE;
  for(u32 w=1;w<=4096;w++){ is(row(w,snapshot)==row(w,copy),"a snapshot and its copy differ",w); is(row(w,copy)>=w*4&&row(w,copy)%64==0,"a row the GPU cannot take",w);
    is(row(w,READ|RENDER|TEXTURE|DMA|COMPOSER)==d_row(w*4,4)&&row(w,READ|WRITE|RENDER|COMPOSER)==d_row(w*4,4)&&row(w,READ|RENDER|FB)==d_row(w*4,4),"a picture for the screen without Android's rows",w); }
  is(row(720,snapshot)==2880,"half of 1440",720); is(!d_screen(12,snapshot)&&!d_screen(12,copy),"asks Android for memory it does not need",720); is(d_screen(12,RENDER|TEXTURE|COMPOSER),"a window's picture",1440);
  puts(bad?"FAILED":"rows: ok"); return bad!=0; }
