// HarmonyOS musl libc 未导出 pthread_cancel / pthread_setcanceltype，提供桩实现防止加载 vulkan.mali.so 失败
int pthread_cancel(unsigned long t){ (void)t; return 38; } // ENOSYS
int pthread_setcanceltype(int k,int*was){ (void)k; if(was)*was=0; return 0; }

// Bifrost/JM PanVK 诊断路径引用的 compiler-rt 符号桩（musl 未提供 128 位除法与栈回溯）
typedef unsigned __int128 u128;
u128 __udivti3(u128 n,u128 d){ if(!d)return 0; u128 q=0,r=0; for(int i=127;i>=0;i--){ int carry=(int)(r>>127); r=(r<<1)|((n>>i)&1); if(carry||r>=d){ r-=d; q|=((u128)1)<<i; } } return q; }
struct KbUnwindContext;
int _Unwind_Backtrace(int(*fn)(void*,void*),void*arg){ (void)fn; (void)arg; return 0; }
void*_Unwind_GetIP(struct KbUnwindContext*ctx){ (void)ctx; return 0; }
