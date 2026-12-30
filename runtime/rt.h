// msh phone runtime: runs HarmonyOS' arm64 programs as ordinary processes of an Android app. No VM, no root.
// Freestanding (no libc: it lives inside processes that have their own), general registers only (the entry does not save SIMD).
#pragma once
extern bool skip_dma_buf_names;
typedef unsigned long u64; typedef long i64; typedef unsigned int u32; typedef int i32; typedef unsigned short u16; typedef unsigned char u8; typedef signed char i8;
#define RT_BASE 0x2000000000ul   // link address; the seccomp filter lets calls from here through
#define RT_END  0x2000400000ul
static inline i64 sc(long n,u64 a=0,u64 b=0,u64 c=0,u64 d=0,u64 e=0,u64 f=0){ register u64 x8 asm("x8")=n; register u64 x0 asm("x0")=a; register u64 x1 asm("x1")=b; register u64 x2 asm("x2")=c; register u64 x3 asm("x3")=d; register u64 x4 asm("x4")=e; register u64 x5 asm("x5")=f;
  asm volatile("svc #0":"+r"(x0):"r"(x8),"r"(x1),"r"(x2),"r"(x3),"r"(x4),"r"(x5):"memory","cc"); return x0; }
enum{ N_ioctl=29,N_mkdirat=34,N_unlinkat=35,N_symlinkat=36,N_faccessat=48,N_ftruncate=46,N_openat=56,N_close=57,N_lseek=62,N_read=63,N_write=64,N_pread=67,N_readlinkat=78,N_fstat=80,N_exit=93,N_exit_group=94,N_futex=98,N_clock=113,N_kill=129,N_tgkill=131,N_sigaltstack=132,N_sigaction=134,N_sigprocmask=135,N_prctl=167,N_getpid=172,N_getuid=174,N_getgid=176,N_gettid=178,N_munmap=215,N_execve=221,N_mmap=222,N_mprotect=226,N_seccomp=277,N_memfd=279 };
enum{ EPERM=1,ENOENT=2,EINTR=4,EBADF=9,EAGAIN=11,ENOMEM=12,EACCES=13,EFAULT=14,EEXIST=17,EINVAL=22,ENOTTY=25,ENAMETOOLONG=36,ENOSYS=38,ENODATA=61,EOPNOTSUPP=95 };
extern "C" { void*memcpy(void*,const void*,u64); void*memset(void*,int,u64); int memcmp(const void*,const void*,u64); u64 strlen(const char*); }
static inline bool eq(const char*a,const char*b){ while(*a&&*a==*b)a++,b++; return *a==*b; }
static inline bool pre(const char*s,const char*p){ while(*p)if(*s++!=*p++)return false; return true; }
void say(const char*f,...);                       // %s %d %x (64 bit)
[[noreturn]] void die(const char*f,...);
extern char root[256]; extern int rootlen; extern int trace; extern const char*prog; extern bool pac_trap;
extern "C" i64 rt_sys(u64*x);                     // x[0..18] of the caller; the answer goes to x0
int install_filter(); void install_sigsys(); void install_sigill(); void lone_page();
