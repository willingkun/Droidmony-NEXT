// HarmonyOS musl libc 未导出 pthread_cancel / pthread_setcanceltype，提供桩实现防止加载 vulkan.mali.so 失败
int pthread_cancel(unsigned long t){ (void)t; return 38; } // ENOSYS
int pthread_setcanceltype(int k,int*was){ (void)k; if(was)*was=0; return 0; }
