// Arm Mali 驱动（/dev/mali0, "kbase", CSF 架构：Mali-G310/G610/G710/G615/G715/G720/G925/G1-Ultra 等）同步时钟封装。
// 通过内核 KCPU 队列等待共享内存中的单调递增序号并触发标准 Linux sync_file，供 Android SurfaceFlinger 与 GPU 同步。
// uapi 结构遵循 Linux mali_kbase（GPL-2.0 WITH Linux-syscall-note）。
#pragma once
#include <stdint.h>
#include <errno.h>
#include <fcntl.h>
#include <unistd.h>
#include <string.h>
#include <sched.h>
#include <sys/ioctl.h>
#include <sys/mman.h>

struct Kbase { int fd=-1; volatile uint64_t*at=nullptr; uint8_t queue=0; int step=0; };
struct KbVersion { uint16_t major,minor; };
struct KbFlags { uint32_t flags; };
union KbAlloc { struct { uint64_t pages,commit,extension,flags; } in; struct { uint64_t flags,va; } out; };
struct KbQueue { uint8_t id,pad[7]; };
struct KbCommand { uint8_t type,pad[7]; uint64_t arg; uint32_t n,flags; };
struct KbEnqueue { uint64_t at; uint32_t n; uint8_t id,pad[3]; };
struct KbWait { uint64_t at,value; uint8_t op,type,pad[6]; };
struct KbFence { int fd,stream; };

// kbase 保持 CQS 事件页为 CPU-cached，写入序号后必须清理缓存行到 PoC（dc cvac + dsb sy），否则内核/GPU 可能读到旧值
static inline void kb_clean(const volatile void*p,size_t n){
#ifdef __aarch64__
  uintptr_t a=(uintptr_t)p&~63ull,e=((uintptr_t)p+n+63ull)&~63ull;
  for(uintptr_t q=a;q<e;q+=64)__asm__ volatile("dc cvac, %0" :: "r"(q) : "memory");
  __asm__ volatile("dsb sy" ::: "memory");
#else
  (void)p; (void)n; __sync_synchronize();
#endif
}

// 轻量探测当前设备是否存在可用的 Mali CSF 驱动（拒绝旧款 Job Manager 驱动）
static inline bool kb_probe_csf(){
  int fd=open("/dev/mali0",O_RDWR|O_CLOEXEC);
  if(fd<0)return false;
  KbVersion v={0,0};
  bool ok=!ioctl(fd,_IOWR(0x80,52,KbVersion),&v);
  close(fd);
  return ok;
}

static bool kb_start(Kbase&k){
  int fd=open("/dev/mali0",O_RDWR|O_CLOEXEC);
  if(fd<0){ k.step=1; return false; }
  auto fail=[&](int s){ int e=errno; k.step=s; close(fd); errno=e; return false; };
  // ioctl 52: CSF 架构版本探测，旧款 Job Manager 驱动会拒绝此调用
  KbVersion v={0,0};
  if(ioctl(fd,_IOWR(0x80,52,KbVersion),&v))return fail(2);
  KbFlags f={0};
  if(ioctl(fd,_IOW(0x80,1,KbFlags),&f))return fail(3);
  long page=sysconf(_SC_PAGESIZE);
  if(page<=0)page=4096;
  // 申请任意 kbase 内存前必须先映射 tracking page（内核按 offset >> PAGE_SHIFT == 3 识别）
  if(mmap(nullptr,(size_t)page,PROT_NONE,MAP_SHARED,fd,3*page)==MAP_FAILED)return fail(4);
  KbAlloc a; memset(&a,0,sizeof a);
  a.in.pages=a.in.commit=(uint64_t)page/4096;
  a.in.flags=0xf|1<<13|1<<19; // CPU/GPU 读写、SAME_VA、本地一致，供 CQS 同步事件使用
  if(ioctl(fd,_IOWR(0x80,5,KbAlloc),&a))return fail(5);
  void*p=mmap(nullptr,(size_t)page,PROT_READ|PROT_WRITE,MAP_SHARED,fd,(off_t)a.out.va);
  if(p==MAP_FAILED)return fail(6);
  KbQueue q; memset(&q,0,sizeof q);
  if(ioctl(fd,_IOR(0x80,45,KbQueue),&q))return fail(7);
  k.at=(volatile uint64_t*)p; k.at[0]=0; k.at[1]=0; kb_clean(k.at,16);
  k.queue=q.id;
  __atomic_store_n(&k.fd,fd,__ATOMIC_RELEASE);
  return true;
}

static bool kb_rebuild(Kbase&k){
  int fd=__atomic_load_n(&k.fd,__ATOMIC_ACQUIRE);
  if(fd<0)return false;
  KbQueue del={k.queue,{}};
  ioctl(fd,_IOW(0x80,46,KbQueue),&del); // KBASE_IOCTL_KCPU_QUEUE_DELETE：清除队列残留孤儿命令
  KbQueue q; memset(&q,0,sizeof q);
  if(ioctl(fd,_IOR(0x80,45,KbQueue),&q))return false;
  k.queue=q.id;
  return true;
}

static bool kb_put(Kbase&k,KbCommand&c){
  int fd=__atomic_load_n(&k.fd,__ATOMIC_ACQUIRE);
  if(fd<0)return false;
  KbEnqueue e; memset(&e,0,sizeof e);
  e.at=(uint64_t)(uintptr_t)&c; e.n=1; e.id=k.queue;
  for(int tries=0;tries<16;tries++){
    int r=ioctl(fd,_IOW(0x80,47,KbEnqueue),&e);
    if(!r)return true;
    if(errno==EINTR){ tries--; continue; }
    if(errno!=EAGAIN&&errno!=ENOSPC)return false;
    sched_yield();
    usleep(200);
  }
  return false;
}

// 创建一个在 kb_done(k, seq) 或更大序号到达后触发的 sync_file；调用方需持队列锁保证序号单调递增
static int kb_fence(Kbase&k,uint64_t seq){
  if(__atomic_load_n(&k.fd,__ATOMIC_ACQUIRE)<0||!k.at||seq==0)return -1;
  KbWait w; memset(&w,0,sizeof w);
  w.at=(uint64_t)(uintptr_t)k.at; w.value=seq-1; w.op=1; w.type=1; // 64 位大于 seq-1
  KbCommand c; memset(&c,0,sizeof c);
  c.type=4; c.arg=(uint64_t)(uintptr_t)&w; c.n=1;
  if(!kb_put(k,c)){
    if(!kb_rebuild(k)||!kb_put(k,c))return -1;
  }
  KbFence f={-1,-1}; memset(&c,0,sizeof c);
  c.type=0; c.arg=(uint64_t)(uintptr_t)&f;
  if(!kb_put(k,c)||f.fd<0){
    if(f.fd>=0)close(f.fd);
    kb_rebuild(k); // 第二条失败必须销毁并重建队列，避免 CQS_WAIT 孤儿命令阻塞后续 fence
    return -1;
  }
  fcntl(f.fd,F_SETFD,FD_CLOEXEC);
  return f.fd;
}

static bool kb_done(Kbase&k,uint64_t seq){
  int fd=__atomic_load_n(&k.fd,__ATOMIC_ACQUIRE);
  if(fd<0||!k.at)return false;
  __atomic_store_n((uint64_t*)k.at,seq,__ATOMIC_SEQ_CST);
  kb_clean(k.at,16);
  int r; do r=ioctl(fd,_IO(0x80,44)); while(r&&errno==EINTR);
  return r==0;
}
