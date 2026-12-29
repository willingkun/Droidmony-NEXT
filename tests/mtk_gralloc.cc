// 验证联发科 AHardwareBuffer 多 FD 布局、64 KiB 页对齐元数据偏移、无 SError volatile 读写、双进程并发写无丢更新及写者崩溃撕裂拦截（M-04/M-05/M-06）。
// 编译与真机运行（需链接 Android libandroid.so）：
//   $NDK/toolchains/llvm/prebuilt/*/bin/aarch64-linux-android31-clang++ -O2 -fPIE -pie -std=c++20 \
//     -Iprotocol tests/mtk_gralloc.cc -landroid -o build/test_mtk_gralloc
//   adb push build/test_mtk_gralloc /data/local/tmp/ && adb shell /data/local/tmp/test_mtk_gralloc
#include <android/hardware_buffer.h>
#include <errno.h>
#include <fcntl.h>
#include <sched.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <sys/wait.h>
#include <unistd.h>
#include "disp.h"

struct NH { int version,numFds,numInts,data[]; };
extern "C" const NH* AHardwareBuffer_getNativeHandle(const AHardwareBuffer*);

static int pixels_strict(const NH*h,u64 min_size){
  for(int i=0;h&&i<h->numFds;i++){
    int fd=h->data[i]; if(fd<0)continue;
    char p[40],l[64]={}; snprintf(p,sizeof p,"/proc/self/fd/%d",fd);
    ssize_t n=readlink(p,l,sizeof l-1);
    struct stat st={};
    bool ok_stat=!fstat(fd,&st);
    printf("  fd[%d]=%d link='%s' st_size=%lld\n",i,fd,n>0?l:"?",ok_stat?(long long)st.st_size:-1LL);
    bool dma=(n>=7&&!memcmp(l,"/dmabuf",7))||(n>=17&&!memcmp(l,"anon_inode:dmabuf",17));
    if(dma&&ok_stat&&(u64)st.st_size>=min_size)return fd;
  }
  return -1;
}

struct Meta { u32 turn; struct { u32 key,len; u8 data[504]; } e[15]; };
static_assert(sizeof(Meta)<=D_META);
static void words(void*to,const void*from,size_t n){
  auto*d=(volatile u32*)to; auto*s=(const volatile u32*)from;
  for(size_t i=0;i<n/4;i++)d[i]=s[i];
}

static bool write_key(int fd,off_t off,u32 key,u32 val){
  struct flock fl={}; fl.l_type=F_WRLCK; fl.l_whence=SEEK_SET; fl.l_start=0; fl.l_len=0;
  int r; do r=fcntl(fd,F_SETLKW,&fl); while(r<0&&errno==EINTR);
  if(r!=0)return false;
  void*p=mmap(0,D_META,PROT_READ|PROT_WRITE,MAP_SHARED,fd,off);
  bool ok=false;
  if(p!=MAP_FAILED){
    auto*at=(volatile Meta*)p;
    u32 a=at->turn; __sync_synchronize();
    if(!(a&1)){
      Meta*buf=(Meta*)calloc(1,sizeof(Meta));
      if(buf){
        words(buf,(const void*)at,sizeof(Meta)); __sync_synchronize();
        if(at->turn==a){
          int slot=-1;
          for(int i=0;i<15;i++){ if(buf->e[i].key==key+1){ slot=i; break; } if(!buf->e[i].key&&slot<0)slot=i; }
          if(slot>=0){
            buf->e[slot].key=key+1; buf->e[slot].len=4; memcpy(buf->e[slot].data,&val,4);
            u32 odd=(a+1u)|1u;
            at->turn=odd; __sync_synchronize();
            words((u32*)at+1,(const u32*)buf+1,sizeof(Meta)-4); __sync_synchronize();
            at->turn=odd+1u; __sync_synchronize();
            ok=true;
          }
        }
        free(buf);
      }
    }
    munmap(p,D_META);
  }
  fl.l_type=F_UNLCK; fcntl(fd,F_SETLKW,&fl);
  return ok;
}

static bool read_key(int fd,off_t off,u32 key,u32*out){
  void*p=mmap(0,D_META,PROT_READ|PROT_WRITE,MAP_SHARED,fd,off);
  if(p==MAP_FAILED)return false;
  auto*at=(volatile Meta*)p;
  Meta*buf=(Meta*)calloc(1,sizeof(Meta));
  bool ok=false;
  for(int i=0;i<1000&&buf;i++){
    u32 a=at->turn; __sync_synchronize();
    if(!(a&1)){ words(buf,(const void*)at,sizeof(Meta)); __sync_synchronize(); if(at->turn==a){ ok=true; break; } }
    sched_yield();
  }
  bool found=false;
  if(ok&&buf){
    for(auto&e:buf->e)if(e.key==key+1&&e.len==4){ memcpy(out,e.data,4); found=true; break; }
  }
  free(buf); munmap(p,D_META);
  return found;
}

int main(){
  setvbuf(stdout,0,_IONBF,0);
  const u32 W=1280,H=2772,bpp=4,stride=d_row(W*bpp,bpp);
  const u64 sz=(u64)stride*H;
  const u64 moff=d_meta_off(sz);
  const u64 need=moff+D_META;
  const u32 rows=(u32)((need+stride-1)/stride);
  printf("64K-aligned meta offset=%llu need=%llu rows=%u (page=%ld)\n",
         (unsigned long long)moff,(unsigned long long)need,rows,sysconf(_SC_PAGESIZE));

  AHardwareBuffer_Desc d={};
  d.width=stride/bpp; d.height=rows; d.layers=1; d.format=AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM;
  d.usage=0x33|0x100|0x200|0x800; // cached CPU RW + GPU + composer
  AHardwareBuffer*b=nullptr;
  int e=AHardwareBuffer_allocate(&d,&b);
  if(e||!b){ printf("AHardwareBuffer_allocate FAILED: %d\n",e); return 1; }
  const NH*h=AHardwareBuffer_getNativeHandle(b);
  printf("AHB allocated: numFds=%d numInts=%d\n",h?h->numFds:-1,h?h->numInts:-1);
  int fd=pixels_strict(h,need);
  if(fd<0){ printf("pixels_strict FAILED\n"); AHardwareBuffer_release(b); return 1; }
  printf("selected pixel dmabuf fd=%d\n",fd);

  // 验证 64 KiB 对齐偏移 mmap 清零无 SError
  void*p=mmap(0,D_META,PROT_READ|PROT_WRITE,MAP_SHARED,fd,(off_t)moff);
  if(p==MAP_FAILED){ printf("mmap at 64K-aligned offset FAILED: errno=%d\n",errno); AHardwareBuffer_release(b); return 1; }
  for(u32 i=0;i<D_META/4;i++)((volatile u32*)p)[i]=0;
  munmap(p,D_META);

  // 跨进程并发压测：父子进程分别向 key=1 和 key=2 各写 2000 次，校验零丢失更新
  const int ROUNDS=2000;
  pid_t pid=fork();
  if(pid==0){
    int werr=0;
    for(int i=1;i<=ROUNDS;i++)if(!write_key(fd,(off_t)moff,2,(u32)i))werr++;
    _exit(werr?1:0);
  }
  int perr=0;
  for(int i=1;i<=ROUNDS;i++)if(!write_key(fd,(off_t)moff,1,(u32)i))perr++;
  int st=0; waitpid(pid,&st,0);
  u32 v1=0,v2=0;
  bool r1=read_key(fd,(off_t)moff,1,&v1),r2=read_key(fd,(off_t)moff,2,&v2);
  printf("multiprocess 2x%d writes: parent_err=%d child_st=%d key1=%u(ok=%d) key2=%u(ok=%d)\n",
         ROUNDS,perr,st,v1,r1,v2,r2);
  if(perr||st||!r1||!r2||v1!=(u32)ROUNDS||v2!=(u32)ROUNDS){
    printf("FAILED: lost update or concurrency fault!\n"); AHardwareBuffer_release(b); return 1;
  }

  // 模拟写者在写入中途崩溃（turn 滞留奇数）：读者与后续写者必须拒绝返回撕裂副本且不回写洗白
  p=mmap(0,D_META,PROT_READ|PROT_WRITE,MAP_SHARED,fd,(off_t)moff);
  ((volatile Meta*)p)->turn=99999u; // 奇数
  __sync_synchronize();
  munmap(p,D_META);
  u32 torn=0;
  bool torn_read=read_key(fd,(off_t)moff,1,&torn);
  bool torn_write=write_key(fd,(off_t)moff,3,42);
  printf("torn odd-turn rejection: read=%d write=%d (want 0, 0)\n",torn_read,torn_write);
  AHardwareBuffer_release(b);
  if(torn_read||torn_write){ printf("FAILED: torn buffer accepted!\n"); return 1; }
  printf("all is well\n");
  return 0;
}
