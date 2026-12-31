// Buffers come from the Android app (those that can be shown) or from the kernel's dma-buf heap;
// fences are points on a KGSL timeline or sync source (Adreno) or on a Mali CSF KCPU clock (kbase.h), real sync files that the GPU and Android understand.
#pragma once
#include "disp.h"
#include "kbase.h"
#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/mman.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/un.h>
#include <sched.h>
#include <sys/syscall.h>
#include <time.h>
#include <unistd.h>
#include <dlfcn.h>
#ifdef SYSTEM_NEW
void*operator new(size_t n); void operator delete(void*p)noexcept;
#else
void*operator new(size_t n){ return calloc(1,n); } void operator delete(void*p)noexcept{ free(p); } void operator delete(void*p,size_t)noexcept{ free(p); }
#endif
#define EXPORT extern "C" __attribute__((visibility("default")))
// 3 态轻量 futex 互斥锁：短自旋后立即睡眠，消除高并发下 sched_yield 空转耗电与发热
struct Lock {
  u32 v=0;
  void lock(){
    u32 z=0;
    if(__atomic_compare_exchange_n(&v,&z,1,false,__ATOMIC_ACQUIRE,__ATOMIC_RELAXED))return;
    for(int i=0;i<64;i++){
      z=0;
      if(__atomic_compare_exchange_n(&v,&z,1,false,__ATOMIC_ACQUIRE,__ATOMIC_RELAXED))return;
#if defined(__aarch64__)
      asm volatile("yield");
#endif
    }
    while(__atomic_exchange_n(&v,2,__ATOMIC_ACQUIRE)!=0)syscall(SYS_futex,&v,128,2,nullptr,nullptr,0);
  }
  bool trylock(){ u32 z=0; return __atomic_compare_exchange_n(&v,&z,1,false,__ATOMIC_ACQUIRE,__ATOMIC_RELAXED); }
  void unlock(){ if(__atomic_exchange_n(&v,0,__ATOMIC_RELEASE)==2)syscall(SYS_futex,&v,129,1,nullptr,nullptr,0); }
};
struct NB { u32 id; u64 off,size; u32 w,h,stride,fmt; u64 usage; }; // off: the inode, which names a dma-buf in every process
struct PL { NB nb; int dst[4],crop[4]; u32 alpha,blend,flags,color; };
struct BufferHandle { int fd,width,stride,height,size,format; u64 usage; void*virAddr; u64 phyAddr; u32 reserveFds,reserveInts; int reserve[]; };
// KGSL SYNCSOURCE_CREATE, CREATE_FENCE and SIGNAL_FENCE（旧 Adreno 6xx 内核回退支持）
struct SyncSource { u32 id,pad[3]; };
struct SourceFence { u32 id; int fd; u32 pad[4]; };
struct PendingFence { u64 seq; int fd; PendingFence*next; };
struct Ctx { int s=-1,kgsl=-1; Kbase mali; u32 tl=0; bool use_source=false; u32 source_id=0; PendingFence*pending=nullptr; u64 submits=0,done=0; u64 cached_seq=0; int cached_fd=-1; };
// 锁职责分离：Xl 保护初始化/连接与 KGSL sync_source，Fl 保护 Mali fence 导出与复用缓存，Dl 保护 seq_done 非阻塞推进，Sl 为最内层 socket 发送锁避免控制包与 D_SHOW 交叉乱序
static Ctx X; static Lock Xl,Fl,Dl,Sl;
static u64 now(){ timespec t; clock_gettime(CLOCK_MONOTONIC,&t); return t.tv_sec*1000000000ull+t.tv_nsec; }
static bool d_send(int s,const DMsg&m,size_t n,const int*fds,int nf){ iovec v={(void*)&m,n}; alignas(8) char c[CMSG_SPACE(4*(D_MAXL+1))]; msghdr h; memset(&h,0,sizeof h); h.msg_iov=&v; h.msg_iovlen=1; if(nf){ memset(c,0,sizeof c); h.msg_control=c; h.msg_controllen=CMSG_SPACE(4*nf); cmsghdr*q=CMSG_FIRSTHDR(&h); q->cmsg_level=SOL_SOCKET; q->cmsg_type=SCM_RIGHTS; q->cmsg_len=CMSG_LEN(4*nf); memcpy(CMSG_DATA(q),fds,4*nf); } Sl.lock(); ssize_t r; do r=sendmsg(s,&h,MSG_NOSIGNAL); while(r<0&&errno==EINTR); Sl.unlock(); return r==(ssize_t)n; }
static bool d_recv(int s,DMsg&m,int*fd){ iovec v={&m,sizeof m}; alignas(8) char c[CMSG_SPACE(16)]; msghdr h; memset(&h,0,sizeof h); h.msg_iov=&v; h.msg_iovlen=1; h.msg_control=c; h.msg_controllen=sizeof c; ssize_t r; do r=recvmsg(s,&h,MSG_CMSG_CLOEXEC); while(r<0&&errno==EINTR); if(fd)*fd=-1; if(r<(ssize_t)D_HEAD)return false; for(cmsghdr*q=CMSG_FIRSTHDR(&h);q;q=CMSG_NXTHDR(&h,q))if(q->cmsg_type==SCM_RIGHTS){ int f; memcpy(&f,CMSG_DATA(q),4); if(fd)*fd=f; else close(f); } return true; }
static int d_connect(){ int s=socket(AF_UNIX,SOCK_SEQPACKET|SOCK_CLOEXEC,0); if(s<0)return -1; sockaddr_un a; memset(&a,0,sizeof a); a.sun_family=AF_UNIX; strcpy(a.sun_path,MSHDISP); if(connect(s,(sockaddr*)&a,offsetof(sockaddr_un,sun_path)+strlen(MSHDISP)+1)){ close(s); return -1; } return s; }
static bool up(){ if(__atomic_load_n(&X.s,__ATOMIC_ACQUIRE)>=0)return true; Xl.lock(); if(X.s<0){ int s=d_connect(); if(s>=0)__atomic_store_n(&X.s,s,__ATOMIC_RELEASE); } Xl.unlock(); return __atomic_load_n(&X.s,__ATOMIC_ACQUIRE)>=0; }
static bool nb_from(const BufferHandle*h,NB*n){ struct stat st; if(!h||h->fd<0||fstat(h->fd,&st))return false; *n=NB{1,(u64)st.st_ino,(u64)h->size,(u32)h->width,(u32)h->height,(u32)h->stride,(u32)h->format,h->usage}; return true; }
// ---- fences ----
// seq_fd 返回约定：>=0 为有效 sync_file fd；-1 表示该 seq 已完成无需等待；-2 表示导出失败（调用方不可当作已完成）
enum { SEQ_DONE=-1, SEQ_ERR=-2 };
struct KtCreate { u64 seqno; u32 id,pad; }; struct KtVal { u64 seqno; u32 tl,pad; }; struct KtSignal { u64 p; u32 count,size; }; struct KtGet { u64 seqno; u32 tl; int fd; };
static bool fences(){
  if(__atomic_load_n(&X.tl,__ATOMIC_ACQUIRE)||__atomic_load_n(&X.use_source,__ATOMIC_ACQUIRE)||__atomic_load_n(&X.mali.fd,__ATOMIC_ACQUIRE)>=0)return true;
  Xl.lock();
  if(!__atomic_load_n(&X.tl,__ATOMIC_ACQUIRE)&&!__atomic_load_n(&X.use_source,__ATOMIC_ACQUIRE)&&__atomic_load_n(&X.mali.fd,__ATOMIC_ACQUIRE)<0){
    if(X.kgsl<0)X.kgsl=open("/dev/kgsl-3d0",O_RDWR|O_CLOEXEC);
    if(X.kgsl>=0){
      KtCreate c={0,0,0};
      if(!ioctl(X.kgsl,_IOWR(9,0x58,KtCreate),&c)&&c.id)__atomic_store_n(&X.tl,c.id,__ATOMIC_RELEASE);
      else if(errno==ENOTTY||errno==EINVAL||errno==EOPNOTSUPP||errno==ENOSYS){
        SyncSource src={};
        // 在 Xl 锁内先写 source_id，最后以 RELEASE 发布 use_source，与读端 ACQUIRE 配对保证 source_id 可见
        if(!ioctl(X.kgsl,_IOWR(9,0x40,SyncSource),&src)){ X.source_id=src.id; __atomic_store_n(&X.use_source,true,__ATOMIC_RELEASE); }
      }
    } else if(kb_start(X.mali))__atomic_store_n(&X.tl,~0u,__ATOMIC_RELEASE);
  }
  bool ok=__atomic_load_n(&X.tl,__ATOMIC_ACQUIRE)!=0||__atomic_load_n(&X.use_source,__ATOMIC_ACQUIRE)||__atomic_load_n(&X.mali.fd,__ATOMIC_ACQUIRE)>=0;
  Xl.unlock();
  return ok;
}
static int source_fd(u64 seq){
  for(auto*p=X.pending;p;p=p->next)if(p->seq==seq)return fcntl(p->fd,F_DUPFD_CLOEXEC,0);
  auto*p=(PendingFence*)malloc(sizeof(PendingFence));
  if(!p)return SEQ_ERR;
  SourceFence f={X.source_id,-1,{}};
  if(ioctl(X.kgsl,_IOWR(9,0x42,SourceFence),&f)||f.fd<0){ free(p); return SEQ_ERR; }
  fcntl(f.fd,F_SETFD,FD_CLOEXEC);
  *p={seq,f.fd,X.pending}; X.pending=p;
  int out=fcntl(f.fd,F_DUPFD_CLOEXEC,0);
  return out>=0?out:SEQ_ERR;
}
static void source_done(){
  for(auto**at=&X.pending;*at;){
    auto*p=*at;
    if(p->seq>__atomic_load_n(&X.done,__ATOMIC_ACQUIRE)){ at=&p->next; continue; }
    SourceFence f={X.source_id,p->fd,{}};
    int r; do r=ioctl(X.kgsl,_IOWR(9,0x43,SourceFence),&f); while(r<0&&errno==EINTR);
    if(r<0&&errno!=EBADF&&errno!=EINVAL){ at=&p->next; continue; }
    *at=p->next; close(p->fd); free(p);
  }
}
static int seq_fd(u64 seq){
  if(!seq||__atomic_load_n(&X.done,__ATOMIC_ACQUIRE)>=seq)return SEQ_DONE;
  if(!fences())return SEQ_ERR;
  if(__atomic_load_n(&X.mali.fd,__ATOMIC_ACQUIRE)>=0){
    Fl.lock();
    if(__atomic_load_n(&X.done,__ATOMIC_ACQUIRE)>=seq){
      if(X.cached_fd>=0&&X.cached_seq<=seq){ close(X.cached_fd); X.cached_fd=-1; X.cached_seq=0; }
      Fl.unlock(); return SEQ_DONE;
    }
    // 同一序号（如 GetDisplayReleaseFence 遍历 64 个 layer）直接 dup 缓存的 sync_file，避免 KCPU 命令 64 倍放大
    if(X.cached_fd>=0&&X.cached_seq==seq){
      int dupfd=fcntl(X.cached_fd,F_DUPFD_CLOEXEC,0);
      Fl.unlock(); return dupfd>=0?dupfd:SEQ_ERR;
    }
    int f=kb_fence(X.mali,seq);
    if(f>=0&&seq>X.cached_seq){
      int keep=fcntl(f,F_DUPFD_CLOEXEC,0);
      if(keep>=0){ if(X.cached_fd>=0)close(X.cached_fd); X.cached_fd=keep; X.cached_seq=seq; }
    }
    Fl.unlock();
    return f>=0?f:SEQ_ERR;
  }
  if(__atomic_load_n(&X.use_source,__ATOMIC_ACQUIRE)){
    Xl.lock();
    int fd=__atomic_load_n(&X.done,__ATOMIC_ACQUIRE)>=seq?SEQ_DONE:source_fd(seq);
    Xl.unlock();
    return fd;
  }
  KtGet g={seq,__atomic_load_n(&X.tl,__ATOMIC_ACQUIRE),-1};
  if(ioctl(X.kgsl,_IOWR(9,0x5C,KtGet),&g)||g.fd<0)return SEQ_ERR;
  return g.fd;
}
static void seq_done(u64 seq){
  Dl.lock();
  bool on=seq>__atomic_load_n(&X.done,__ATOMIC_RELAXED);
  if(on){
    // Mali 路径先写 CQS + 清缓存 + 发 CS_EVENT_SIGNAL，再发布 X.done，确保无锁读到新 X.done 时事件已可见
    if(__atomic_load_n(&X.mali.fd,__ATOMIC_ACQUIRE)>=0)kb_done(X.mali,seq);
    __atomic_store_n(&X.done,seq,__ATOMIC_RELEASE);
  }
  Dl.unlock();
  if(on&&Fl.trylock()){
    if(X.cached_fd>=0&&X.cached_seq<=seq){ close(X.cached_fd); X.cached_fd=-1; X.cached_seq=0; }
    Fl.unlock();
  }
  if(on&&X.kgsl>=0){
    if(__atomic_load_n(&X.use_source,__ATOMIC_ACQUIRE)){ Xl.lock(); source_done(); Xl.unlock(); }
    else { u32 tl=__atomic_load_n(&X.tl,__ATOMIC_ACQUIRE); if(tl&&tl!=~0u){ KtVal v={seq,tl,0}; KtSignal s={(u64)&v,1,sizeof v}; ioctl(X.kgsl,_IOW(9,0x5B,KtSignal),&s); } }
  }
}
// ---- buffers ----
struct HeapAlloc { u64 len; u32 fd,fd_flags; u64 heap_flags; };
static int heap_alloc(u64 n){ static int h=-1; int fd=__atomic_load_n(&h,__ATOMIC_ACQUIRE); if(fd<0){ int o=open("/dev/dma_heap/system",O_RDONLY|O_CLOEXEC); if(o>=0){ int exp=-1; if(!__atomic_compare_exchange_n(&h,&exp,o,false,__ATOMIC_ACQ_REL,__ATOMIC_ACQUIRE))close(o); fd=__atomic_load_n(&h,__ATOMIC_ACQUIRE); } } HeapAlloc a={(n+4095)&~4095ull,0,O_RDWR|O_CLOEXEC,0}; if(fd<0||ioctl(fd,_IOWR('H',0,HeapAlloc),&a))return -1; return (int)a.fd; }
static int ask_alloc(DMsg&m){ if(!up())return -1; int fd=-1; static Lock l; l.lock(); bool ok=d_send(X.s,m,D_HEAD,nullptr,0)&&d_recv(X.s,m,&fd)&&fd>=0; l.unlock(); return ok?fd:-1; }
static int plain_alloc(u64 n){ int fd=heap_alloc(n); if(fd>=0)return fd; DMsg m; memset(&m,0,D_HEAD); m.type=D_PLAIN; m.size=(n+4095)&~4095ull; return ask_alloc(m); }
static int screen_alloc(u32 w,u32 h,u32 fmt,u64 usage,u32 stride,u64 size){ if(!d_screen(fmt,usage))return -1; DMsg m; memset(&m,0,D_HEAD); m.type=D_ALLOC; m.w=(int)w; m.h=(int)h; m.fmt=fmt; m.usage=usage; m.stride=stride; m.size=size; return ask_alloc(m); }
static void screen_free(int fd,u32 fmt,u64 usage){ struct stat st; if(__atomic_load_n(&X.s,__ATOMIC_ACQUIRE)<0||!d_screen(fmt,usage)||fstat(fd,&st))return; DMsg m; memset(&m,0,D_HEAD); m.type=D_FREE; m.seq=(u64)st.st_ino; d_send(X.s,m,D_HEAD,nullptr,0); }
struct BufSync { u64 flags; }; static void cpu_sync(int fd,bool end){ BufSync s={3ull|(end?4:0)}; ioctl(fd,_IOW('b',0,BufSync),&s); }
