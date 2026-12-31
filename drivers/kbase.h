// Arm Mali 驱动（/dev/mali0, "kbase"）同步时钟封装：
// - CSF 架构（Mali-G310/G610/G710/G615/G715/G720/G925/G1-Ultra 等）：使用 KCPU 队列等待共享内存单调序号并触发 sync_file；
// - Job Manager 架构（Bifrost/Valhall JM，如麒麟 990 Mali-G76、麒麟 9000/9000E Mali-G78）：通过 SOFT_EVENT_WAIT + SOFT_FENCE_TRIGGER 原子对导出 sync_file，并由 KBASE_IOCTL_SOFT_EVENT_UPDATE 唤醒（来自上游 #184 / #217）。
// uapi 结构遵循 Linux mali_kbase（GPL-2.0 WITH Linux-syscall-note）。
#pragma once
#include <stdint.h>
#include <errno.h>
#include <fcntl.h>
#include <unistd.h>
#include <string.h>
#include <sched.h>
#include <poll.h>
#include <sys/ioctl.h>
#include <sys/mman.h>

enum { KB_JM_SLOTS=128 };
struct KbJmSlot { uint64_t seq; uint8_t state,atom1,atom2; }; // state: 0 空闲, 1 等待 kb_done, 2 已置位待回收
struct Kbase {
  int fd=-1;
  volatile uint64_t*at=nullptr;
  uint8_t queue=0;
  int step=0;
  int last_errno=0;
  bool jm=false;
  int stream=-1;
  uint8_t*ev=nullptr;
  KbJmSlot slot[KB_JM_SLOTS]={};
  uint8_t atom_busy[256]={};
  uint64_t jm_done_seq=0;
  uint32_t jm_stride=0;
};
struct KbVersion { uint16_t major,minor; };
struct KbFlags { uint32_t flags; };
union KbAlloc { struct { uint64_t pages,commit,extension,flags; } in; struct { uint64_t flags,va; } out; };
struct KbQueue { uint8_t id,pad[7]; };
struct KbCommand { uint8_t type,pad[7]; uint64_t arg; uint32_t n,flags; };
struct KbEnqueue { uint64_t at; uint32_t n; uint8_t id,pad[3]; };
struct KbWait { uint64_t at,value; uint8_t op,type,pad[6]; };
struct KbFence { int fd,stream; };
struct KbStream { char name[32]; };
struct KbSoftEvent { uint64_t event; uint32_t status,flags; };
struct KbJmSubmit { uint64_t addr; uint32_t atoms,stride; };
struct KbAtom { uint64_t jc; uint64_t udata[2]; uint64_t extres; uint16_t nr_extres,jit; uint8_t pre[4]; uint8_t atom,prio,dev,jslot; uint32_t core_req; uint8_t renderpass,pad[15]; };
static_assert(sizeof(KbAtom)==64,"kbase JM atom layout");
struct KbAtomPair { uint64_t seq_nr; KbAtom atom; };
static_assert(sizeof(KbAtomPair)==72,"kbase JM atom v3 layout");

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

// 探测当前设备 Mali 驱动模式：0=无/不可用, 1=CSF, 2=JM (uAPI v11)
static inline int kb_probe_mode(){
  int fd=open("/dev/mali0",O_RDWR|O_CLOEXEC);
  if(fd<0)return 0;
  KbVersion v={0,0};
  int mode=0;
  if(!ioctl(fd,_IOWR(0x80,52,KbVersion),&v))mode=1;
  else {
    v={0,0};
    if(!ioctl(fd,_IOWR(0x80,0,KbVersion),&v)&&v.major==11)mode=2;
  }
  close(fd);
  return mode;
}

static inline bool kb_probe_csf(){ return kb_probe_mode()==1; }
static inline bool kb_probe_jm(){ return kb_probe_mode()==2; }

static inline int kb_jm_update(Kbase&k,unsigned i,uint32_t status){
  KbSoftEvent e={(uint64_t)(uintptr_t)(k.ev+i),status,0};
  int r; do r=ioctl(k.fd,_IOW(0x80,28,KbSoftEvent),&e); while(r&&errno==EINTR);
  return r;
}

// 优先尝试华为 72 字节带 seq_nr 的 JM atom 布局，遇到 EINVAL 时回退标准 64 字节布局
static inline bool kb_jm_submit(Kbase&k,const KbAtom*atoms,uint32_t count){
  auto run=[&](uint32_t stride)->bool{
    KbAtomPair w[2];
    const void*ptr=atoms;
    if(stride==sizeof(KbAtomPair)){ memset(w,0,sizeof w); for(uint32_t i=0;i<count;i++)w[i].atom=atoms[i]; ptr=w; }
    KbJmSubmit sub={(uint64_t)(uintptr_t)ptr,count,stride};
    int r; do r=ioctl(k.fd,_IOW(0x80,2,KbJmSubmit),&sub); while(r&&errno==EINTR);
    return !r;
  };
  if(k.jm_stride)return run(k.jm_stride);
  if(run(sizeof(KbAtomPair))){ k.jm_stride=sizeof(KbAtomPair); return true; }
  if(errno==EINVAL&&run(sizeof(KbAtom))){ k.jm_stride=sizeof(KbAtom); return true; }
  return false;
}

static inline void kb_jm_drain(Kbase&k){
  for(int i=0;i<512;i++){
    pollfd p={k.fd,POLLIN,0};
    if(poll(&p,1,0)<=0)break;
    uint8_t e[24];
    if(read(k.fd,e,sizeof e)!=(ssize_t)sizeof e)break;
    uint8_t a=e[4];
    if(a&&a<255)k.atom_busy[a]=0;
  }
}

static inline void kb_jm_reap(Kbase&k){
  kb_jm_drain(k);
  for(unsigned i=0;i<KB_JM_SLOTS;i++){
    KbJmSlot&s=k.slot[i];
    if(s.state==2&&!k.atom_busy[s.atom1]&&!k.atom_busy[s.atom2]){
      kb_jm_update(k,i,0);
      s.state=0; s.seq=0; s.atom1=s.atom2=0;
    }
  }
}

static inline int kb_jm_fence(Kbase&k,uint64_t seq){
  kb_jm_reap(k);
  if(seq<=k.jm_done_seq){
    int a=0; for(int x=1;x<255;x++)if(!k.atom_busy[x]){ a=x; break; }
    if(!a)return -1;
    KbAtom w; memset(&w,0,sizeof w); KbFence f={-1,k.stream};
    w.jc=(uint64_t)(uintptr_t)&f; w.atom=(uint8_t)a; w.core_req=0x202;
    if(!kb_jm_submit(k,&w,1))return -1;
    k.atom_busy[a]=1;
    return f.fd;
  }
  int si=-1; for(unsigned i=0;i<KB_JM_SLOTS;i++)if(!k.slot[i].state){ si=(int)i; break; }
  int a1=0,a2=0; for(int a=1;a<255;a++)if(!k.atom_busy[a]){ if(!a1)a1=a; else { a2=a; break; } }
  if(si<0||!a1||!a2)return -1;
  KbAtom w[2]; memset(w,0,sizeof w); KbFence f={-1,k.stream};
  w[0].jc=(uint64_t)(uintptr_t)(k.ev+si); w[0].atom=(uint8_t)a1; w[0].core_req=0x205; // SOFT_EVENT_WAIT
  w[1].jc=(uint64_t)(uintptr_t)&f; w[1].atom=(uint8_t)a2; w[1].core_req=0x202;          // SOFT_FENCE_TRIGGER
  w[1].pre[0]=(uint8_t)a1; w[1].pre[1]=2;
  if(!kb_jm_submit(k,w,2))return -1;
  k.atom_busy[a1]=k.atom_busy[a2]=1;
  KbJmSlot&s=k.slot[si]; s.seq=seq; s.state=1; s.atom1=(uint8_t)a1; s.atom2=(uint8_t)a2;
  if(f.fd>=0)fcntl(f.fd,F_SETFD,FD_CLOEXEC);
  return f.fd;
}

static inline bool kb_jm_done(Kbase&k,uint64_t seq){
  if(seq>k.jm_done_seq)k.jm_done_seq=seq;
  for(unsigned i=0;i<KB_JM_SLOTS;i++){
    KbJmSlot&s=k.slot[i];
    if(s.state==1&&s.seq<=seq&&!kb_jm_update(k,i,1))s.state=2;
  }
  return true;
}

static bool kb_start(Kbase&k){
  k.step=0; k.last_errno=0; k.jm=false; k.stream=-1; k.ev=nullptr; k.jm_stride=0;
  int fd=open("/dev/mali0",O_RDWR|O_CLOEXEC);
  if(fd<0){ k.step=1; k.last_errno=errno; return false; }
  auto fail=[&](int s){ int e=errno; k.step=s; k.last_errno=e; close(fd); errno=e; return false; };
  // ioctl 52: CSF 架构版本探测，旧款 Job Manager 驱动会拒绝此调用
  KbVersion v={0,0};
  if(ioctl(fd,_IOWR(0x80,52,KbVersion),&v)){
    // 回退探测 Job Manager uAPI v11（麒麟 990 / 9000 / 9000E 等）
    v={0,0};
    if(ioctl(fd,_IOWR(0x80,0,KbVersion),&v)||v.major!=11)return fail(2);
    KbFlags ff={0};
    if(ioctl(fd,_IOW(0x80,1,KbFlags),&ff))return fail(3);
    long page=sysconf(_SC_PAGESIZE); if(page<=0)page=4096;
    if(mmap(nullptr,(size_t)page,PROT_NONE,MAP_SHARED,fd,3*page)==MAP_FAILED)return fail(4);
    KbStream sc; memset(&sc,0,sizeof sc); memcpy(sc.name,"msh",4);
    long r=ioctl(fd,_IOW(0x80,24,KbStream),&sc);
    if(r<0)r=ioctl(fd,_IOW(0x80,18,KbStream),&sc);
    if(r<0)return fail(5);
    int stream=(int)r;
    KbAlloc a; memset(&a,0,sizeof a);
    a.in.pages=a.in.commit=(uint64_t)page/4096;
    a.in.flags=0xFul|(1ul<<11)|(1ul<<13); // CPU/GPU 读写、本地一致、SAME_VA
    if(ioctl(fd,_IOWR(0x80,5,KbAlloc),&a)){ int e=errno; close(stream); errno=e; return fail(6); }
    void*p=mmap(nullptr,(size_t)page,PROT_READ|PROT_WRITE,MAP_SHARED,fd,(off_t)a.out.va);
    if(p==MAP_FAILED){ int e=errno; close(stream); errno=e; return fail(7); }
    memset(p,0,(size_t)page); memset(k.slot,0,sizeof k.slot); memset(k.atom_busy,0,sizeof k.atom_busy);
    fcntl(stream,F_SETFD,FD_CLOEXEC);
    k.ev=(uint8_t*)p; k.stream=stream; k.jm=true; k.jm_done_seq=0;
    __atomic_store_n(&k.fd,fd,__ATOMIC_RELEASE);
    return true;
  }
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
  k.queue=q.id; k.jm=false;
  __atomic_store_n(&k.fd,fd,__ATOMIC_RELEASE);
  return true;
}

static bool kb_rebuild(Kbase&k){
  if(k.jm)return false;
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
  if(__atomic_load_n(&k.fd,__ATOMIC_ACQUIRE)<0||seq==0)return -1;
  if(k.jm)return kb_jm_fence(k,seq);
  if(!k.at)return -1;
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
  if(fd<0)return false;
  if(k.jm)return kb_jm_done(k,seq);
  if(!k.at)return false;
  __atomic_store_n((uint64_t*)k.at,seq,__ATOMIC_SEQ_CST);
  kb_clean(k.at,16);
  int r; do r=ioctl(fd,_IO(0x80,44)); while(r&&errno==EINTR);
  return r==0;
}
