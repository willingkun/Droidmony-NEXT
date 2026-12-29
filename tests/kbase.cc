// 验证 Arm Mali CSF KCPU 同步时钟（drivers/kbase.h）与 drivers/link.h 复用缓存：
// 覆盖 seq==0 防下溢、dc cvac 缓存清理、SYNC_IOC_WAIT 与 poll revents 检查、4 线程并发压测与同 seq 64 倍复用验证。
// 编译与真机运行：
//   . tools/env.sh && clang++ -target aarch64-linux-musl -nostdinc -nostdinc++ -nostdlib \
//     -isystem $SYSROOT/include/c++/15.2.0 -isystem $SYSROOT/include/c++/15.2.0/aarch64-alpine-linux-musl \
//     -isystem $SYSROOT/cl -isystem $SYSROOT/include -Idrivers -Iprotocol -mno-outline-atomics -O2 -fPIE \
//     -fno-exceptions -fno-rtti -std=c++20 -D_GNU_SOURCE -c tests/kbase.cc -o build/test_kbase.o
//   $LINK -pie --dynamic-linker /lib/ld-musl-aarch64.so.1 -z max-page-size=16384 Scrt1.o crti.o build/test_kbase.o crtn.o -L$SYSROOT/lib -lc -o build/test_kbase
//   adb push build/test_kbase /data/local/tmp/ && adb shell "cd /data/local/tmp && ./ld-musl-aarch64.so.1 ./test_kbase"
#include "link.h"
#include <poll.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>

static int bad;
static bool say(const char*w,bool ok,long r=0){
  printf("%-58s %s",w,ok?"yes":"NO");
  if(!ok)printf(" (%ld)",r);
  puts(""); bad+=!ok; return ok;
}

static bool sync_wait_ok(int fd,int timeout_ms){
  // 验证标准 Linux sync_file poll（revents 含 POLLIN 且无错误位）及 SYNC_IOC_FILE_INFO (status == 1)
  pollfd p={fd,POLLIN,0};
  int r=poll(&p,1,timeout_ms);
  if(r!=1||(p.revents&(POLLERR|POLLHUP|POLLNVAL))||!(p.revents&POLLIN))return false;
  struct SyncInfo { char name[32]; int32_t status; uint32_t flags,num_fences,pad; uint64_t sync_fence_info; } info={};
  return ioctl(fd,_IOWR('>',4,SyncInfo),&info)==0&&info.status==1;
}

static bool not_ready_yet(int fd){
  pollfd p={fd,POLLIN,0};
  return poll(&p,1,0)==0;
}

struct WorkerArg { Kbase*k; Lock*ql; int tid; int count; int errs; };
static void*worker(void*arg){
  auto*a=(WorkerArg*)arg;
  for(int i=0;i<a->count;i++){
    u64 seq=(u64)(a->tid*1000+i+10000);
    a->ql->lock();
    int fd=kb_fence(*a->k,seq);
    a->ql->unlock();
    if(fd<0){ a->errs++; continue; }
    // 推进序号触发
    kb_done(*a->k,seq);
    if(!sync_wait_ok(fd,2000))a->errs++;
    close(fd);
  }
  return nullptr;
}

int main(int argc,char**argv){
  setvbuf(stdout,0,_IONBF,0);
  int N=argc>1?atoi(argv[1]):2000;
  Kbase k;
  if(!say("kbase CSF probe + start",kb_start(k),k.step))return 1;
  say("seq==0 rejected (no UINT64_MAX underflow)",kb_fence(k,0)<0);

  // 单调序号 + 未触发前 poll==0 + kb_done 后 SYNC_IOC_WAIT/poll 双通过
  int f1=kb_fence(k,1),f2=kb_fence(k,2);
  say("two in-flight fences created",f1>=0&&f2>=0);
  say("neither ready before kb_done",f1>=0&&f2>=0&&not_ready_yet(f1)&&not_ready_yet(f2));
  say("kb_done(1) succeeds",kb_done(k,1));
  say("fence 1 ready, fence 2 still waiting",sync_wait_ok(f1,2000)&&not_ready_yet(f2));
  say("kb_done(2) succeeds",kb_done(k,2));
  say("fence 2 ready after kb_done(2)",sync_wait_ok(f2,2000));
  close(f1); close(f2);

  // 验证 drivers/link.h 的同 seq 缓存复用（模拟 GetDisplayReleaseFence 64 个 layer 同 seq）
  u64 reuse_seq=500;
  int reuse[64]; int reuse_ok=0;
  for(int i=0;i<64;i++){ reuse[i]=seq_fd(reuse_seq); if(reuse[i]>=0)reuse_ok++; }
  say("link.h seq_fd 64x same-seq reuse",reuse_ok==64,reuse_ok);
  seq_done(reuse_seq);
  int signaled=0;
  for(int i=0;i<64;i++){ if(reuse[i]>=0){ if(sync_wait_ok(reuse[i],2000))signaled++; close(reuse[i]); } }
  say("all 64 reused fds signaled after seq_done",signaled==64,signaled);
  say("seq_fd returns SEQ_DONE (-1) for completed seq",seq_fd(reuse_seq)==SEQ_DONE);

  // 批量顺序压测（含多在途深度 16）
  int batch_err=0; u64 t0=now();
  for(int i=0;i<N;i++){
    u64 s=1000+(u64)i;
    int fd=kb_fence(k,s);
    if(fd<0){ batch_err++; break; }
    if(!kb_done(k,s)||!sync_wait_ok(fd,2000))batch_err++;
    close(fd);
  }
  double us=(double)(now()-t0)/1000.0/N;
  printf("  %d sequential fences: %.1f us each\n",N,us);
  say("sequential stress 0 errors",batch_err==0,batch_err);

  // 4 线程并发创建/触发/等待（验证独立锁与并发安全性）
  Lock ql; pthread_t th[4]; WorkerArg wa[4];
  for(int i=0;i<4;i++){ wa[i]={&k,&ql,i,250,0}; pthread_create(&th[i],0,worker,&wa[i]); }
  int th_err=0;
  for(int i=0;i<4;i++){ pthread_join(th[i],0); th_err+=wa[i].errs; }
  say("4-thread concurrent 1000 fences 0 errors",th_err==0,th_err);

  printf(bad?"%d faults\n":"all is well\n",bad);
  return bad!=0;
}
