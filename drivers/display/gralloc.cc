// Screen and texture buffers: replaces the vendor's libdisplay_buffer_vdi_impl. HarmonyOS' programs, Vulkan and Android's window use the same memory and nothing is copied.
// The class layout follows IDisplayBufferVdi of the firmware.
#include "link.h"
#include "ohos.h"
enum { OK=0, FAIL=-1, BAD=-3, UNSUPPORTED=-5 };
struct AllocInfo { u32 w,h; u64 usage; u32 format,expected; };
struct Plane { u32 offset,hinc,vinc,pad; }; // as libsurface reads them: 16 bytes each, step to the next pixel, step to the next row
struct Layout { u32 format; Vec<Plane> planes; }; static_assert(sizeof(Layout)==32);
// 元数据表位于图像缓冲之后（按 D_META_ALIGN=64 KiB 对齐，兼容 4K/16K/64K 页内核）的 D_META(8 KiB) 区域内，供共享同一 fd 的进程读写。
// 严禁在此区域执行原子 RMW 指令（swp/ldadd/ldxr）或 memset（可能生成 dc zva）：在联发科未缓存内存上会触发硬件 SError 导致整机内核崩溃重启。
// 方案：写者使用进程内锁 metal + 独立锁文件 /dev/msh/meta.lock 的 F_OFD_SETLKW（按 buffer inode 偏移互斥，崩溃自动释放且不受 close(dmabuf) 影响；
// 独立环境回退到 dma-buf 的 F_SETLKW）保证跨进程单写者互斥，再以普通 32 位 volatile 逐字写入严格递增 seqlock；读者无锁校验偶数一致快照，失败不返回撕裂数据。
struct Meta { u32 turn; struct { u32 key,len; u8 data[504]; } e[15]; }; static_assert(sizeof(Meta)<=D_META); static Lock metal;
static void words(void*to,const void*from,size_t n){ auto*d=(volatile u32*)to; auto*s=(const volatile u32*)from; for(size_t i=0;i<n/4;i++)d[i]=s[i]; }
#ifndef F_OFD_SETLKW
#define F_OFD_SETLKW 38
#endif
static int meta_lock_fd(){
  static int lfd=-1;
  int fd=__atomic_load_n(&lfd,__ATOMIC_ACQUIRE);
  if(fd>=0)return fd;
  int o=open("/dev/msh/meta.lock",O_RDWR|O_CREAT|O_CLOEXEC,0666);
  if(o<0)return -1;
  int exp=-1;
  if(!__atomic_compare_exchange_n(&lfd,&exp,o,false,__ATOMIC_ACQ_REL,__ATOMIC_ACQUIRE))close(o);
  return __atomic_load_n(&lfd,__ATOMIC_ACQUIRE);
}
// 进程内 64 槽元数据 mmap 映射缓存（受 metal 保护）：消除高频 GetMetadata/SetMetadata 引起的 mmap/munmap 与跨核 TLB shootdown。
// 每次命中前强制校验 (fd, st_ino, off) 防止 fd 复用串缓冲；FreeMem 时立即 evict 释放映射。
struct MetaSlot { int fd; u64 ino; off_t off; volatile Meta*at; u64 tick; };
static MetaSlot mcache[64]; static u64 mtick;
static volatile Meta*meta_map_cached(int fd,u64 ino,off_t off){
  int free_i=-1,lru_i=0; u64 lru_t=~0ull;
  for(int i=0;i<64;i++){
    auto&s=mcache[i];
    if(s.at){
      if(s.fd==fd){
        if(s.ino==ino&&s.off==off){ s.tick=++mtick; return s.at; }
        munmap((void*)s.at,D_META); s={-1,0,0,nullptr,0};
        if(free_i<0)free_i=i;
        continue;
      }
      if(s.tick<lru_t){ lru_t=s.tick; lru_i=i; }
    } else if(free_i<0)free_i=i;
  }
  void*p=mmap(0,D_META,PROT_READ|PROT_WRITE,MAP_SHARED,fd,off);
  if(p==MAP_FAILED)return nullptr;
  int idx=free_i>=0?free_i:lru_i;
  if(mcache[idx].at)munmap((void*)mcache[idx].at,D_META);
  mcache[idx]={fd,ino,off,(volatile Meta*)p,++mtick};
  return mcache[idx].at;
}
static void meta_evict(int fd){
  if(fd<0)return;
  metal.lock();
  for(auto&s:mcache)if(s.at&&s.fd==fd){ munmap((void*)s.at,D_META); s={-1,0,0,nullptr,0}; }
  metal.unlock();
}
// 轻量元数据访问作用域：持有 metal 与（写模式下的）跨进程 F_OFD_SETLKW 锁，零堆分配、按需读写单槽位且保持 32 位 volatile 访问
struct MetaAccess {
  volatile Meta*at=nullptr; int lock_fd=-1; int lock_cmd=0; off_t lock_off=0;
  explicit MetaAccess(const BufferHandle&h,bool write=false){
    metal.lock();
    if(h.fd<0||h.size<=0)return;
    struct stat st;
    off_t off=(off_t)d_meta_off((u64)h.size);
    if(fstat(h.fd,&st)||st.st_size<off+(off_t)D_META)return;
    if(write){
      int lfd=meta_lock_fd();
      struct flock fl={}; fl.l_type=F_WRLCK; fl.l_whence=SEEK_SET;
      if(lfd>=0){
        fl.l_start=(off_t)((u64)st.st_ino&0x7fffffffULL); fl.l_len=1;
        int r; do r=fcntl(lfd,F_OFD_SETLKW,&fl); while(r<0&&errno==EINTR);
        if(r==0){ lock_fd=lfd; lock_cmd=F_OFD_SETLKW; lock_off=fl.l_start; }
      }
      if(lock_fd<0){
        fl.l_start=0; fl.l_len=0;
        int r; do r=fcntl(h.fd,F_SETLKW,&fl); while(r<0&&errno==EINTR);
        if(r!=0)return;
        lock_fd=h.fd; lock_cmd=F_SETLKW; lock_off=0;
      }
    }
    at=meta_map_cached(h.fd,(u64)st.st_ino,off);
  }
  ~MetaAccess(){
    if(lock_fd>=0){
      struct flock fl={}; fl.l_type=F_UNLCK; fl.l_whence=SEEK_SET; fl.l_start=lock_off; fl.l_len=lock_cmd==F_OFD_SETLKW?1:0;
      fcntl(lock_fd,lock_cmd,&fl);
    }
    metal.unlock();
  }
};
static u32 bpp(u32 f){ switch(f){ case 0:case 40:return 1; case 3:case 4:case 5:case 6:case 7:case 8:case 9:case 10:case 14:case 15:case 16:case 17:case 18:case 21:case 30:case 31:case 32:case 33:case 41:return 2; case 13:return 3; case 39:return 8; } return 4; }
// Format 38 is plain bytes, as long as "wide": pictures compressed for the GPU (ASTC: animated wallpapers, icons) come as one row of millions of them.
static bool layout(const AllocInfo&a,u32*stride,u64*size){ if(!a.w||!a.h||(a.format!=38&&(a.w>65536||a.h>65536)))return false; u32 h=(a.h+1)&~1u; switch(a.format){
  case 24:case 25:case 28:case 29: *stride=(a.w+255)&~255u; *size=(u64)*stride*h*3/2; break; case 35:case 36: *stride=(a.w*2+255)&~255u; *size=(u64)*stride*h*3/2; break;
  case 22:case 23:case 26:case 27: *stride=(a.w+255)&~255u; *size=(u64)*stride*h*2; break; case 38: *stride=a.w; *size=(u64)a.w*a.h; break;
  default:
    *stride=d_plain(a.usage)?d_tight(a.w*bpp(a.format),bpp(a.format)):d_row(a.w*bpp(a.format),bpp(a.format));
    *size=(u64)*stride*a.h; } if(a.expected>*size)*size=a.expected; return *size<(1ull<<31); }
struct Buffers {
  virtual ~Buffers(){}
  virtual int32_t AllocMem(const AllocInfo&a,BufferHandle*&out)const{ out=nullptr; u32 st; u64 sz; if(!layout(a,&st,&sz))return BAD; u64 moff=d_meta_off(sz); int fd=screen_alloc(a.w,a.h,a.format,a.usage,st,sz); if(fd<0)fd=plain_alloc(moff+D_META); if(fd<0){ HiLogPrint(3,6,0xD001400,"mshbuf","%{public}ux%{public}u format %{public}u: %{public}d",a.w,a.h,a.format,errno); return -6; }
    auto*h=(BufferHandle*)calloc(1,sizeof(BufferHandle)); if(!h){ close(fd); return -6; } h->fd=fd; h->width=(int)a.w; h->height=(int)a.h; h->stride=(int)st; h->size=(int)sz; h->format=(int)a.format; h->usage=a.usage;
    { struct stat fst; if(!fstat(fd,&fst)&&fst.st_size>=(off_t)(moff+D_META)){ metal.lock(); volatile Meta*p=meta_map_cached(fd,(u64)fst.st_ino,(off_t)moff); if(p){ p->turn=0; for(int i=0;i<15;i++){ p->e[i].key=0; p->e[i].len=0; } __sync_synchronize(); } metal.unlock(); } }
    out=h; return OK; }
  virtual void FreeMem(const BufferHandle&c)const{ auto*h=(BufferHandle*)&c; if(h->virAddr)munmap(h->virAddr,h->size); h->virAddr=nullptr; 
    if(h->fd>=0){ meta_evict(h->fd); screen_free(h->fd,(u32)h->format,h->usage); }
    if(h->fd>=0)close(h->fd); h->fd=-1; for(u32 i=0;i<h->reserveFds;i++)if(h->reserve[i]>=0)close(h->reserve[i]); free(h); }
  virtual void*Mmap(const BufferHandle&c)const{ auto*h=(BufferHandle*)&c; if(h->virAddr)return h->virAddr; void*p=mmap(0,h->size,PROT_READ|PROT_WRITE,MAP_SHARED,h->fd,0); if(p==MAP_FAILED){ HiLogPrint(3,6,0xD001400,"mshbuf","mmap %{public}d: %{public}d",h->size,errno); return nullptr; } return h->virAddr=p; }
  virtual int32_t Unmap(const BufferHandle&c)const{ auto*h=(BufferHandle*)&c; if(h->virAddr)munmap(h->virAddr,h->size); h->virAddr=nullptr; return OK; }
  virtual int32_t FlushCache(const BufferHandle&h)const{ cpu_sync(h.fd,true); return OK; } virtual int32_t InvalidateCache(const BufferHandle&h)const{ cpu_sync(h.fd,false); return OK; }
  virtual int32_t IsSupportedAlloc(const void*,void*)const{ return UNSUPPORTED; }
  virtual int32_t RegisterBuffer(const BufferHandle&){ return OK; }
  virtual int32_t SetMetadata(const BufferHandle&h,u32 key,const Vec<u8>&v){
    if(v.size()>sizeof(Meta::e[0].data))return BAD;
    MetaAccess m(h,true); if(!m.at)return FAIL;
    // 已持跨进程独占写锁：若 turn 为奇数说明前任写者在写入中途崩溃，拒绝使用并回写撕裂副本
    u32 cur=m.at->turn; __sync_synchronize();
    if(cur&1)return FAIL;
    int slot=-1;
    for(int i=0;i<15;i++){ u32 k=m.at->e[i].key; if(k==key+1){ slot=i; break; } if(!k&&slot<0)slot=i; }
    if(slot<0)return -6;
    u32 tmp[128]={}; u32 nw=(u32)((v.size()+3)/4);
    if(v.size())memcpy(tmp,v.b,v.size());
    u32 odd=(cur+1u)|1u;
    m.at->turn=odd; __sync_synchronize();
    m.at->e[slot].key=key+1;
    m.at->e[slot].len=(u32)v.size();
    if(nw)words((void*)m.at->e[slot].data,tmp,(size_t)nw*4);
    __sync_synchronize();
    m.at->turn=odd+1u; __sync_synchronize();
    return OK;
  }
  virtual int32_t GetMetadata(const BufferHandle&h,u32 key,Vec<u8>&v){
    MetaAccess m(h,false); if(!m.at)return FAIL;
    u32 tmp[128];
    for(int r=0;r<1000;r++){
      u32 a=m.at->turn; __sync_synchronize();
      if(!(a&1)){
        int found=-1;
        for(int i=0;i<15;i++)if(m.at->e[i].key==key+1){ found=i; break; }
        u32 n=0;
        if(found>=0){
          n=m.at->e[found].len;
          if(n>sizeof(Meta::e[0].data))n=0;
          u32 nw=(n+3)/4;
          if(nw)words(tmp,(const void*)m.at->e[found].data,(size_t)nw*4);
        }
        __sync_synchronize();
        if(m.at->turn==a){
          if(found<0)return UNSUPPORTED;
          v.resize(n);
          if(n)memcpy(v.b,tmp,n);
          return OK;
        }
      }
      sched_yield();
    }
    return FAIL;
  }
  virtual int32_t ListMetadataKeys(const BufferHandle&h,Vec<u32>&v){
    MetaAccess m(h,false); if(!m.at)return FAIL;
    u32 keys[15];
    for(int r=0;r<1000;r++){
      u32 a=m.at->turn; __sync_synchronize();
      if(!(a&1)){
        u32 n=0;
        for(int i=0;i<15;i++){ u32 k=m.at->e[i].key; if(k)keys[n++]=k-1; }
        __sync_synchronize();
        if(m.at->turn==a){ v.resize(n); if(n)memcpy(v.b,keys,(size_t)n*4); return OK; }
      }
      sched_yield();
    }
    return FAIL;
  }
  virtual int32_t EraseMetadataKey(const BufferHandle&h,u32 key){
    MetaAccess m(h,true); if(!m.at)return FAIL;
    u32 cur=m.at->turn; __sync_synchronize();
    if(cur&1)return FAIL;
    int slot=-1;
    for(int i=0;i<15;i++)if(m.at->e[i].key==key+1){ slot=i; break; }
    if(slot<0)return OK;
    u32 odd=(cur+1u)|1u;
    m.at->turn=odd; __sync_synchronize();
    m.at->e[slot].key=0; m.at->e[slot].len=0;
    __sync_synchronize();
    m.at->turn=odd+1u; __sync_synchronize();
    return OK;
  }
  virtual int32_t GetImageLayout(const BufferHandle&h,Layout&l)const{ auto&v=l.planes; u32 st=(u32)h.stride,y=st*(u32)((h.height+1)&~1); int f=h.format; l.format=(u32)f; if(f==24||f==25){ v.resize(3); v.b[0]={0,1,st}; v.b[f==24?1:2]={y,2,st}; v.b[f==24?2:1]={y+1,2,st}; return OK; } if(f==35||f==36){ v.resize(3); v.b[0]={0,2,st}; v.b[f==35?1:2]={y,4,st}; v.b[f==35?2:1]={y+2,4,st}; return OK; } v.resize(1); v.b[0]={0,bpp(f),st}; return OK; }
  virtual int32_t IsSupportAllocPassthrough(const AllocInfo&)const{ return OK; } // every process allocates for itself: no round trip to allocator_host
  virtual int32_t ReAllocMem(const AllocInfo&a,const BufferHandle&,BufferHandle*&out)const{ return AllocMem(a,out); }
  virtual int32_t CloneDmaBufferHandle(const BufferHandle&,BufferHandle*&)const{ return UNSUPPORTED; }
};
EXPORT Buffers*CreateDisplayBufferVdi(){ return new Buffers; }
EXPORT void DestroyDisplayBufferVdi(Buffers*b){ delete b; }
