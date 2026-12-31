// The front of the phone's Vulkan driver. All work is done by Mesa, which drives the phone's GPU directly, in the process that draws: Turnip (vulkan.tu.so) an Adreno, PanVK (vulkan.mali.so for CSF, vulkan.mali.jm.so for Job Manager) a Mali.
// This file adds what HarmonyOS expects beside it: VK_OHOS_native_buffer and VK_OHOS_external_memory, turned into Linux dma-bufs and sync files.
#define VK_NO_PROTOTYPES
#define VK_ENABLE_BETA_EXTENSIONS
#define VK_USE_PLATFORM_OHOS
#include <vulkan/vulkan.h>
#include <vulkan/vk_icd.h>
#include <pthread.h>
#include "link.h"
extern "C" int HiLogPrint(int type,int level,unsigned domain,const char*tag,const char*fmt,...);
#define LOG(l,...) HiLogPrint(3,l,0xD001400,"mshvk",__VA_ARGS__)
enum { ST_NATIVE_BUFFER=1000453001, ST_SWAPCHAIN_IMAGE=1000453002 }; // VK_OHOS_native_buffer is not in the public headers
struct VkNativeBufferOHOS { VkStructureType sType; const void*pNext; BufferHandle*handle; };
#define API static VKAPI_ATTR
static PFN_vkGetInstanceProcAddr tu_gipa; static PFN_GetPhysicalDeviceProcAddr tu_gpdpa; static PFN_vkGetDeviceProcAddr tu_gdpa; static VkInstance inst; static VkDevice dev0; static u32 dev_gen=1;
static bool mali; static bool loaded_ok; static pthread_once_t load_once=PTHREAD_ONCE_INIT;
// 队列 -> 设备映射表，支持多设备场景准确归属 VkDevice（避免硬编码全局 dev0）
struct QMap { VkQueue q; VkDevice d; }; static QMap qmap[32]; static Lock ql;
static void q_note(VkQueue q,VkDevice d){ if(!q||!d)return; ql.lock(); for(auto&e:qmap)if(e.q==q||!e.q){ e.q=q; e.d=d; break; } ql.unlock(); }
static void q_drop_dev(VkDevice d){ if(!d)return; ql.lock(); for(auto&e:qmap)if(e.d==d)e={}; ql.unlock(); }
static VkDevice dev_of(VkQueue q){ ql.lock(); VkDevice d=VK_NULL_HANDLE; for(auto&e:qmap)if(e.q==q){ d=e.d; break; } ql.unlock(); return d?d:__atomic_load_n(&dev0,__ATOMIC_ACQUIRE); }
// 16 槽 VkQueue 哈希分片锁：统一保护 vkQueueSubmit / vkQueueSubmit2 / vkQueueBindSparse / vkQueueSignalReleaseImageOHOS，同一队列严格串行符合 Vulkan 规范
static Lock submit_l[16];
struct QLock {
  Lock&l;
  explicit QLock(VkQueue q):l(submit_l[((u64)q>>4^(u64)q>>12)&15]){ l.lock(); }
  ~QLock(){ l.unlock(); }
};
static bool try_open_icd(const char*so,bool is_mali){
  void*l=dlopen(so,RTLD_NOW|RTLD_LOCAL);
  if(!l){ LOG(6,"no driver (%{public}s): %{public}s",so,dlerror()); return false; }
  auto gipa=(PFN_vkGetInstanceProcAddr)dlsym(l,"vk_icdGetInstanceProcAddr");
  if(!gipa){ LOG(6,"missing vk_icdGetInstanceProcAddr in %{public}s",so); dlclose(l); return false; }
  tu_gipa=gipa;
  tu_gpdpa=(PFN_GetPhysicalDeviceProcAddr)dlsym(l,"vk_icdGetPhysicalDeviceProcAddr");
  auto neg=(VkResult(*)(u32*))dlsym(l,"vk_icdNegotiateLoaderICDInterfaceVersion");
  u32 v=5; if(neg)neg(&v);
  mali=is_mali;
  LOG(4,"loaded %{public}s",so);
  return true;
}
static void load_init(){
  const char*want=getenv("MSH_GPU_DRIVER");
  bool force_mali=want&&!strcmp(want,"panvk");
  bool force_jm=want&&!strcmp(want,"panvk-jm");
  bool force_tu=want&&!strcmp(want,"turnip");
  int kg=(force_mali||force_jm)?-1:open("/dev/kgsl-3d0",O_RDWR|O_CLOEXEC);
  bool has_kgsl=kg>=0; if(kg>=0)close(kg);
  int mali_mode=(force_tu||force_jm||force_mali)?0:kb_probe_mode();
  const char*tu_so="/vendor/lib64/passthrough/vulkan.tu.so";
  const char*mali_so="/vendor/lib64/passthrough/vulkan.mali.so";
  const char*mali_jm_so="/vendor/lib64/passthrough/vulkan.mali.jm.so";
  if(force_tu){ loaded_ok=try_open_icd(tu_so,false); return; }
  if(force_jm){ loaded_ok=try_open_icd(mali_jm_so,true)||try_open_icd(mali_so,true); return; }
  if(force_mali){ loaded_ok=try_open_icd(mali_so,true); return; }
  if(has_kgsl){
    loaded_ok=try_open_icd(tu_so,false)||(mali_mode==1&&try_open_icd(mali_so,true))||(mali_mode==2&&(try_open_icd(mali_jm_so,true)||try_open_icd(mali_so,true)));
    return;
  }
  if(mali_mode==2){
    loaded_ok=try_open_icd(mali_jm_so,true);
    if(!loaded_ok){ LOG(5,"JM PanVK missing or failed, falling back to CSF PanVK"); loaded_ok=try_open_icd(mali_so,true); }
    return;
  }
  if(mali_mode==1){ loaded_ok=try_open_icd(mali_so,true); return; }
  LOG(6,"no supported GPU device (/dev/kgsl-3d0 or CSF/JM /dev/mali0)");
  loaded_ok=false;
}
static bool load(){ pthread_once(&load_once,load_init); return loaded_ok; }
#define I(n) ((PFN_##n)tu_gipa(inst,#n))                                                        // the driver's own function
// 按传入设备 d 动态解析设备函数指针，避免多设备或 dev0 重建时调错分派表
#define D_ON(d,n) ([&]()->PFN_##n{ auto gd=__atomic_load_n(&tu_gdpa,__ATOMIC_ACQUIRE); return (d)&&gd?(PFN_##n)gd((d),#n):nullptr; }())
// 使用原子指针与 dev_gen 代际缓存：避免 -fno-threadsafe-statics 下竞争，且 dev0 销毁/重建后自动刷新
#define D(n) ([]()->PFN_##n{ static PFN_##n f; static u32 fg; u32 g=__atomic_load_n(&dev_gen,__ATOMIC_ACQUIRE); PFN_##n p=__atomic_load_n(&f,__ATOMIC_ACQUIRE); if(!p||__atomic_load_n(&fg,__ATOMIC_RELAXED)!=g){ auto gd=__atomic_load_n(&tu_gdpa,__ATOMIC_ACQUIRE); auto d=__atomic_load_n(&dev0,__ATOMIC_ACQUIRE); p=gd&&d?(PFN_##n)gd(d,#n):nullptr; if(p){ __atomic_store_n(&f,p,__ATOMIC_RELEASE); __atomic_store_n(&fg,g,__ATOMIC_RELEASE); } } return p; }())
static const VkBaseInStructure*find(const void*p,int t){ for(auto*s=(const VkBaseInStructure*)p;s;s=s->pNext)if((int)s->sType==t)return s; return nullptr; }
// a chain without what only HarmonyOS knows. The structures belong to the caller, so the links are put back afterwards
struct Without { struct { VkBaseInStructure*at; const VkBaseInStructure*was; } u[16]; int n=0; const void*head; Without(const void*p){ head=p; VkBaseInStructure*prev=nullptr; for(auto*s=(VkBaseInStructure*)p;s;s=(VkBaseInStructure*)s->pNext){ int t=(int)s->sType; bool ours=t==ST_NATIVE_BUFFER||t==ST_SWAPCHAIN_IMAGE||(t>=1000452000&&t<1000453000)||t==VK_STRUCTURE_TYPE_EXTERNAL_MEMORY_IMAGE_CREATE_INFO||t==VK_STRUCTURE_TYPE_EXPORT_MEMORY_ALLOCATE_INFO||t==VK_STRUCTURE_TYPE_EXTERNAL_FORMAT_OHOS||t==VK_STRUCTURE_TYPE_IMPORT_NATIVE_BUFFER_INFO_OHOS; if(!ours){ prev=s; continue; } if(!prev)head=s->pNext; else if(n<16){ u[n++]={prev,prev->pNext}; prev->pNext=s->pNext; } } } ~Without(){ while(n)n--,u[n].at->pNext=u[n].was; } };
// ---- what has to be remembered about a picture ----
// 归属 VkDevice 防止设备销毁重建与句柄地址复用时跨设备误命中旧记录
struct Pic { VkDevice d; u64 h; int fmt; VkDeviceMemory own; Pic*next; }; static Pic*pics[1024]; static Lock pl; static u32 slot(u64 h){ return (h>>4^h>>14)&1023; }
static void pic_add(VkDevice d,u64 h,int fmt,VkDeviceMemory own){ Pic*p=(Pic*)calloc(1,sizeof(Pic)); if(!p)return; p->d=d; p->h=h; p->fmt=fmt; p->own=own; pl.lock(); p->next=pics[slot(h)]; pics[slot(h)]=p; pl.unlock(); }
static bool pic_get(VkDevice d,u64 h,Pic*o,bool take=false){ pl.lock(); for(Pic**p=&pics[slot(h)];*p;p=&(*p)->next)if((*p)->h==h&&(*p)->d==d){ Pic*q=*p; *o=*q; if(take){ *p=q->next; free(q); } pl.unlock(); return true; } pl.unlock(); return false; }
static void pic_drop_dev(VkDevice d,PFN_vkFreeMemory df){ if(!d)return; Pic*dead=nullptr; pl.lock(); for(auto&head:pics)for(Pic**p=&head;*p;){ if((*p)->d==d){ Pic*q=*p; *p=q->next; q->next=dead; dead=q; } else p=&(*p)->next; } pl.unlock(); while(dead){ Pic*q=dead; dead=q->next; if(q->own&&df)df(d,q->own,nullptr); free(q); } }
static VkFormat vkfmt(int f){ switch(f){ case 3:return VK_FORMAT_R5G6B5_UNORM_PACK16; case 11:case 12:return VK_FORMAT_R8G8B8A8_UNORM; case 13:return VK_FORMAT_R8G8B8_UNORM; case 19:case 20:return VK_FORMAT_B8G8R8A8_UNORM; case 34:return VK_FORMAT_A2B10G10R10_UNORM_PACK32; case 39:return VK_FORMAT_R16G16B16A16_SFLOAT; case 24:case 25:return VK_FORMAT_G8_B8R8_2PLANE_420_UNORM; case 35:case 36:return VK_FORMAT_G10X6_B10X6R10X6_2PLANE_420_UNORM_3PACK16; } return VK_FORMAT_UNDEFINED; }
static u32 pixel(VkFormat f){ switch((int)f){ case VK_FORMAT_R8_UNORM:return 1; case VK_FORMAT_R5G6B5_UNORM_PACK16:case VK_FORMAT_R8G8_UNORM:return 2; case VK_FORMAT_R8G8B8_UNORM:return 3; case VK_FORMAT_R16G16B16A16_SFLOAT:case VK_FORMAT_R16G16B16A16_UNORM:return 8; } return 4; }
static int ext_of(const void*p){ auto*e=(const VkExternalFormatOHOS*)find(p,VK_STRUCTURE_TYPE_EXTERNAL_FORMAT_OHOS); return e?(int)e->externalFormat:0; }
typedef BufferHandle*(*gethandle_t)(const void*);
static BufferHandle*handle_of(const void*b){
  static gethandle_t f;
  gethandle_t p=__atomic_load_n(&f,__ATOMIC_ACQUIRE);
  if(!p){
    p=(gethandle_t)dlsym(RTLD_DEFAULT,"OH_NativeBuffer_GetBufferHandle");
    if(!p)if(void*l=dlopen("libsurface.z.so",RTLD_NOW))p=(gethandle_t)dlsym(l,"OH_NativeBuffer_GetBufferHandle");
    if(p)__atomic_store_n(&f,p,__ATOMIC_RELEASE);
  }
  return p?p(b):nullptr;
}
// ---- memory: a HarmonyOS buffer is a dma-buf ----
// 同一 VkDevice 下所有 dma-buf 的 memoryTypeBits 恒定，首次查询后按设备缓存；设备销毁时清理防止地址复用命中过期值
static struct { VkDevice d; u32 bits; } dma_bits_cache[4];
static void dma_bits_drop_dev(VkDevice d){
  if(!d)return;
  for(auto&e:dma_bits_cache){
    VkDevice exp=d;
    if(__atomic_compare_exchange_n(&e.d,&exp,(VkDevice)VK_NULL_HANDLE,false,__ATOMIC_ACQ_REL,__ATOMIC_RELAXED))
      __atomic_store_n(&e.bits,0,__ATOMIC_RELEASE);
  }
}
static u32 fd_types(VkDevice d,int fd){
  for(auto&e:dma_bits_cache)if(__atomic_load_n(&e.d,__ATOMIC_ACQUIRE)==d)return __atomic_load_n(&e.bits,__ATOMIC_RELAXED);
  VkMemoryFdPropertiesKHR p={VK_STRUCTURE_TYPE_MEMORY_FD_PROPERTIES_KHR,nullptr,0};
  auto f=D_ON(d,vkGetMemoryFdPropertiesKHR);
  u32 bits=f&&!f(d,VK_EXTERNAL_MEMORY_HANDLE_TYPE_DMA_BUF_BIT_EXT,fd,&p)?p.memoryTypeBits:0;
  if(bits&&d){
    for(auto&e:dma_bits_cache){
      VkDevice z=VK_NULL_HANDLE;
      if(__atomic_compare_exchange_n(&e.d,&z,d,false,__ATOMIC_ACQ_REL,__ATOMIC_RELAXED)){ __atomic_store_n(&e.bits,bits,__ATOMIC_RELEASE); break; }
      if(z==d)break;
    }
  }
  return bits;
}
// Mali 外部共享 dma-buf 导入统一附加 D_VK_DISPLAY_MARK 标记（protocol/disp.h -> drivers/mali/mali.patch），清除 BASE_MEM_COHERENT_SYSTEM 以消除 ACE-Lite 64B(16px) 条纹残影
static const VkBaseInStructure for_screen={(VkStructureType)D_VK_DISPLAY_MARK,nullptr};
static VkResult import(VkDevice d,const BufferHandle*h,const void*next,VkDeviceMemory*o){
  const int fd=h->fd;
  VkBaseInStructure mark=for_screen;
  if(mali){ mark.pNext=(const VkBaseInStructure*)next; next=&mark; }
  struct stat st={};
  u32 bits=fd_types(d,fd);
  int fs_err=0; if(fstat(fd,&st))fs_err=errno;
  int c=fcntl(fd,F_DUPFD_CLOEXEC,0);
  int dup_err=c<0?errno:0;
  if(fs_err||st.st_size<=0||!bits||c<0){
    if(c>=0)close(c);
    LOG(6,"import rejected: fmt=%{public}d %{public}dx%{public}d usage=0x%{public}llx fd=%{public}d size=%{public}lld bits=0x%{public}x fstat_err=%{public}d dup_err=%{public}d",
        h->format,h->width,h->height,(unsigned long long)h->usage,fd,(long long)st.st_size,bits,fs_err,dup_err);
    return VK_ERROR_INVALID_EXTERNAL_HANDLE;
  }
  VkImportMemoryFdInfoKHR im={VK_STRUCTURE_TYPE_IMPORT_MEMORY_FD_INFO_KHR,next,VK_EXTERNAL_MEMORY_HANDLE_TYPE_DMA_BUF_BIT_EXT,c};
  VkMemoryAllocateInfo a={VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO,&im,(VkDeviceSize)st.st_size,(u32)__builtin_ctz(bits)};
  VkResult r=D_ON(d,vkAllocateMemory)(d,&a,nullptr,o);
  if(r){
    close(c);
    LOG(6,"import failed: %{public}d fmt=%{public}d %{public}dx%{public}d usage=0x%{public}llx size=%{public}lld bits=0x%{public}x",
        r,h->format,h->width,h->height,(unsigned long long)h->usage,(long long)st.st_size,bits);
  }
  return r;
}
// 按 (VkDevice, VkDeviceMemory) 跟踪真实分配/dma-buf 大小，供 vkBindImageMemory / vkBindImageMemory2 校验边界，防止 PanVK 对 AFBC header memset 越界触发 ArkWeb SEGV_ACCERR（如 DeepSeek.OH）
struct MemRec { VkDevice d; u64 h; VkDeviceSize size; MemRec*next; }; static MemRec*mems[1024]; static Lock meml;
static void mem_add(VkDevice d,VkDeviceMemory m,VkDeviceSize sz){ if(!d||!m||!sz)return; u64 h=(u64)m; meml.lock(); for(MemRec*q=mems[slot(h)];q;q=q->next)if(q->d==d&&q->h==h){ q->size=sz; meml.unlock(); return; } MemRec*q=(MemRec*)calloc(1,sizeof(MemRec)); if(q){ q->d=d; q->h=h; q->size=sz; q->next=mems[slot(h)]; mems[slot(h)]=q; } meml.unlock(); }
static VkDeviceSize mem_get(VkDevice d,VkDeviceMemory m){ if(!d||!m)return 0; u64 h=(u64)m; VkDeviceSize sz=0; meml.lock(); for(MemRec*q=mems[slot(h)];q;q=q->next)if(q->d==d&&q->h==h){ sz=q->size; break; } meml.unlock(); return sz; }
static void mem_del(VkDevice d,VkDeviceMemory m){ if(!m)return; u64 h=(u64)m; meml.lock(); for(MemRec**p=&mems[slot(h)];*p;p=&(*p)->next)if((!d||(*p)->d==d)&&(*p)->h==h){ MemRec*q=*p; *p=q->next; free(q); break; } meml.unlock(); }
static void mem_drop_dev(VkDevice d){ if(!d)return; meml.lock(); for(auto&head:mems)for(MemRec**p=&head;*p;){ if((*p)->d==d){ MemRec*q=*p; *p=q->next; free(q); } else p=&(*p)->next; } meml.unlock(); }
static bool check_bind_oob(VkDevice d,VkImage image,VkDeviceMemory memory,VkDeviceSize memoryOffset){
  if(!mali||!d||!image||!memory)return false;
  VkDeviceSize msz=mem_get(d,memory);
  if(!msz)return false;
  // 按传入设备 d 解析函数指针，避免多设备场景走全局 dev0 缓存
  auto gd=__atomic_load_n(&tu_gdpa,__ATOMIC_ACQUIRE);
  auto f=gd?(PFN_vkGetImageMemoryRequirements)gd(d,"vkGetImageMemoryRequirements"):nullptr;
  VkMemoryRequirements req={};
  if(f)f(d,image,&req);
  if(memoryOffset>=msz||(req.size&&req.size>msz-memoryOffset)){
    static u32 warned;
    if(__atomic_add_fetch(&warned,1,__ATOMIC_RELAXED)<=10)
      LOG(6,"bind OOB rejected: offset=0x%{public}llx req=0x%{public}llx mem=0x%{public}llx",(unsigned long long)memoryOffset,(unsigned long long)req.size,(unsigned long long)msz);
    return true;
  }
  return false;
}
API VkResult x_vkAllocateMemory(VkDevice d,const VkMemoryAllocateInfo*a,const VkAllocationCallbacks*c,VkDeviceMemory*o){
  if(auto*im=(const VkImportNativeBufferInfoOHOS*)find(a->pNext,VK_STRUCTURE_TYPE_IMPORT_NATIVE_BUFFER_INFO_OHOS)){
    BufferHandle*h=handle_of(im->buffer); if(!h)return VK_ERROR_INVALID_EXTERNAL_HANDLE;
    Without w(a->pNext); VkResult r=import(d,h,w.head,o);
    if(!r&&o&&*o){ struct stat st={}; if(!fstat(h->fd,&st)&&st.st_size>0)mem_add(d,*o,(VkDeviceSize)st.st_size); }
    return r;
  }
  Without w(a->pNext);
  VkMemoryAllocateInfo k=*a; k.pNext=w.head;
  VkBaseInStructure mark=for_screen;
  VkDeviceSize real_sz=a->allocationSize;
  // 标准 VkImportMemoryFdInfoKHR 导入外部 dma-buf 时附加防残影标记并记录真实内核 st_size
  if(auto*ifd=(const VkImportMemoryFdInfoKHR*)find(w.head,VK_STRUCTURE_TYPE_IMPORT_MEMORY_FD_INFO_KHR)){
    if(ifd->handleType==VK_EXTERNAL_MEMORY_HANDLE_TYPE_DMA_BUF_BIT_EXT){
      struct stat st={};
      if(ifd->fd>=0&&!fstat(ifd->fd,&st)&&st.st_size>0)real_sz=(VkDeviceSize)st.st_size;
      if(mali&&!find(w.head,D_VK_DISPLAY_MARK)){ mark.pNext=(const VkBaseInStructure*)w.head; k.pNext=&mark; }
    }
  }
  VkResult r=D_ON(d,vkAllocateMemory)(d,&k,c,o);
  if(!r&&o&&*o)mem_add(d,*o,real_sz);
  return r;
}
API void x_vkFreeMemory(VkDevice d,VkDeviceMemory m,const VkAllocationCallbacks*c){ if(m)mem_del(d,m); if(auto fn=D_ON(d,vkFreeMemory))fn(d,m,c); }
// ---- pictures ----
// A picture for a HarmonyOS buffer that is only named when the memory comes: its rows are those of the buffer this thread asked about just before
static __thread struct { int w,h; u32 stride; } asked;
API VkResult x_vkCreateImage(VkDevice d,const VkImageCreateInfo*ci,const VkAllocationCallbacks*c,VkImage*o){ auto*nb=(const VkNativeBufferOHOS*)find(ci->pNext,ST_NATIVE_BUFFER); auto*ex=(const VkExternalMemoryImageCreateInfo*)find(ci->pNext,VK_STRUCTURE_TYPE_EXTERNAL_MEMORY_IMAGE_CREATE_INFO); int ext=ext_of(ci->pNext); bool shared=nb||ext||(ex&&(ex->handleTypes&VK_EXTERNAL_MEMORY_HANDLE_TYPE_OH_NATIVE_BUFFER_BIT_OHOS))||find(ci->pNext,ST_SWAPCHAIN_IMAGE); if(!shared)return D_ON(d,vkCreateImage)(d,ci,c,o); // not DMA_BUF images: Mesa Zink's YUV video frames carry their own plane offsets
  const BufferHandle*h=nb?nb->handle:nullptr; VkImageCreateInfo k=*ci; int fmt=h?h->format:ext; if(k.format==VK_FORMAT_UNDEFINED)k.format=vkfmt(fmt); bool yuv=k.format==VK_FORMAT_G8_B8R8_2PLANE_420_UNORM||k.format==VK_FORMAT_G10X6_B10X6R10X6_2PLANE_420_UNORM_3PACK16;
  u32 px=yuv?(k.format==VK_FORMAT_G8_B8R8_2PLANE_420_UNORM?1:2):pixel(k.format); u64 st=h?(u64)h->stride:yuv?(k.extent.width*px+255)&~255ull:asked.w==(int)k.extent.width&&asked.h==(int)k.extent.height&&asked.stride>=k.extent.width*px?asked.stride:d_row(k.extent.width*px,px); VkSubresourceLayout pls[2]; memset(pls,0,sizeof pls); pls[0].rowPitch=pls[1].rowPitch=st; pls[1].offset=st*((k.extent.height+1)&~1u); // as drivers/display/gralloc.cc lays them out
  Without w(ci->pNext); VkImageDrmFormatModifierExplicitCreateInfoEXT m={VK_STRUCTURE_TYPE_IMAGE_DRM_FORMAT_MODIFIER_EXPLICIT_CREATE_INFO_EXT,w.head,0,yuv?2u:1u,pls}; VkExternalMemoryImageCreateInfo e={VK_STRUCTURE_TYPE_EXTERNAL_MEMORY_IMAGE_CREATE_INFO,&m,VK_EXTERNAL_MEMORY_HANDLE_TYPE_DMA_BUF_BIT_EXT}; k.pNext=&e; k.tiling=VK_IMAGE_TILING_DRM_FORMAT_MODIFIER_EXT; VkResult r=D_ON(d,vkCreateImage)(d,&k,c,o); if(r){ LOG(6,"picture %{public}ux%{public}u format %{public}d: %{public}d",k.extent.width,k.extent.height,k.format,r); return r; }
  VkDeviceMemory own=VK_NULL_HANDLE; if(h&&h->fd>=0){ r=import(d,h,nullptr,&own); if(!r)r=D_ON(d,vkBindImageMemory)(d,*o,own,0); if(r){ D_ON(d,vkDestroyImage)(d,*o,c); if(own)D_ON(d,vkFreeMemory)(d,own,nullptr); return r; } } pic_add(d,(u64)*o,fmt,own); return VK_SUCCESS; }
API void x_vkDestroyImage(VkDevice d,VkImage i,const VkAllocationCallbacks*c){ Pic p={}; bool k=i&&pic_get(d,(u64)i,&p,true); D_ON(d,vkDestroyImage)(d,i,c); if(k&&p.own)D_ON(d,vkFreeMemory)(d,p.own,nullptr); }
API VkResult x_vkBindImageMemory(VkDevice d,VkImage image,VkDeviceMemory memory,VkDeviceSize memoryOffset){
  if(check_bind_oob(d,image,memory,memoryOffset))return VK_ERROR_OUT_OF_DEVICE_MEMORY;
  return D_ON(d,vkBindImageMemory)(d,image,memory,memoryOffset);
}
API VkResult x_vkBindImageMemory2(VkDevice d,u32 n,const VkBindImageMemoryInfo*b){ for(u32 i=0;i<n;i++){ auto*nb=(const VkNativeBufferOHOS*)find(b[i].pNext,ST_NATIVE_BUFFER); Pic p={}; if(nb&&nb->handle){ if(pic_get(d,(u64)b[i].image,&p)&&p.own)continue; VkDeviceMemory m; VkResult r=import(d,nb->handle,nullptr,&m); if(!r)r=D_ON(d,vkBindImageMemory)(d,b[i].image,m,0); if(r)return r; pic_get(d,(u64)b[i].image,&p,true); pic_add(d,(u64)b[i].image,p.fmt?p.fmt:nb->handle->format,m); continue; } if(!b[i].memory)continue;
  // Mali 绑定前校验 offset + 图像所需内存 <= VkDeviceMemory 真实大小，防止 PanVK 对 AFBC header memset 越界触发 ArkWeb SEGV_ACCERR 崩溃
  if(check_bind_oob(d,b[i].image,b[i].memory,b[i].memoryOffset))return VK_ERROR_OUT_OF_DEVICE_MEMORY;
  if(VkResult r=D_ON(d,vkBindImageMemory2)(d,1,b+i))return r; } return VK_SUCCESS; }
API VkResult x_vkCreateImageView(VkDevice d,const VkImageViewCreateInfo*c,const VkAllocationCallbacks*a,VkImageView*o){ VkImageViewCreateInfo v=*c; Pic p={}; if(v.format==VK_FORMAT_UNDEFINED&&pic_get(d,(u64)v.image,&p))v.format=vkfmt(p.fmt); return D_ON(d,vkCreateImageView)(d,&v,a,o); }
// 25 and 36 are HarmonyOS' formats with red-difference first (NV21, what cameras give); Vulkan only knows the other order, so the two are exchanged here
API VkResult x_vkCreateSamplerYcbcrConversion(VkDevice d,const VkSamplerYcbcrConversionCreateInfo*c,const VkAllocationCallbacks*a,VkSamplerYcbcrConversion*o){ VkSamplerYcbcrConversionCreateInfo v=*c; int e=ext_of(c->pNext); Without w(c->pNext); if(v.format==VK_FORMAT_UNDEFINED)v.format=vkfmt(e?e:24); if(e==25||e==36){ v.components.r=VK_COMPONENT_SWIZZLE_B; v.components.b=VK_COMPONENT_SWIZZLE_R; } v.pNext=w.head; return D_ON(d,vkCreateSamplerYcbcrConversion)(d,&v,a,o); }
API VkResult x_vkGetPhysicalDeviceImageFormatProperties2(VkPhysicalDevice p,const VkPhysicalDeviceImageFormatInfo2*i,VkImageFormatProperties2*o){ auto*e=(const VkPhysicalDeviceExternalImageFormatInfo*)find(i->pNext,VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_EXTERNAL_IMAGE_FORMAT_INFO); bool ohos=e&&e->handleType==VK_EXTERNAL_MEMORY_HANDLE_TYPE_OH_NATIVE_BUFFER_BIT_OHOS; if(!ohos)return I(vkGetPhysicalDeviceImageFormatProperties2)(p,i,o); VkPhysicalDeviceImageFormatInfo2 k=*i; k.pNext=nullptr; VkResult r=I(vkGetPhysicalDeviceImageFormatProperties2)(p,&k,o); if(!r){ if(auto*x=(VkExternalImageFormatProperties*)find(o->pNext,VK_STRUCTURE_TYPE_EXTERNAL_IMAGE_FORMAT_PROPERTIES))x->externalMemoryProperties={VK_EXTERNAL_MEMORY_FEATURE_DEDICATED_ONLY_BIT|VK_EXTERNAL_MEMORY_FEATURE_IMPORTABLE_BIT,(VkExternalMemoryHandleTypeFlags)e->handleType,(VkExternalMemoryHandleTypeFlags)e->handleType}; if(auto*u=(VkNativeBufferUsageOHOS*)find(o->pNext,VK_STRUCTURE_TYPE_NATIVE_BUFFER_USAGE_OHOS))u->OHOSNativeBufferUsage=0x300; } return r; }
// ---- HarmonyOS' own entries ----
API VkResult x_vkGetNativeBufferPropertiesOHOS(VkDevice d,const OH_NativeBuffer*b,VkNativeBufferPropertiesOHOS*o){ BufferHandle*h=handle_of(b); struct stat st; if(!h||h->fd<0||fstat(h->fd,&st)||st.st_size<=0)return VK_ERROR_INVALID_EXTERNAL_HANDLE; o->allocationSize=(VkDeviceSize)st.st_size; o->memoryTypeBits=fd_types(d,h->fd); asked={h->width,h->height,(u32)h->stride}; if(auto*f=(VkNativeBufferFormatPropertiesOHOS*)find(o->pNext,VK_STRUCTURE_TYPE_NATIVE_BUFFER_FORMAT_PROPERTIES_OHOS)){ int m=h->format; bool yuv=m==24||m==25||m==35||m==36; f->format=yuv?VK_FORMAT_UNDEFINED:vkfmt(m); f->externalFormat=f->format==VK_FORMAT_UNDEFINED?(u64)m:0;
  f->formatFeatures=VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT|VK_FORMAT_FEATURE_COLOR_ATTACHMENT_BIT|VK_FORMAT_FEATURE_COLOR_ATTACHMENT_BLEND_BIT|VK_FORMAT_FEATURE_BLIT_SRC_BIT|VK_FORMAT_FEATURE_BLIT_DST_BIT|VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT|VK_FORMAT_FEATURE_TRANSFER_SRC_BIT|VK_FORMAT_FEATURE_TRANSFER_DST_BIT|(yuv?VK_FORMAT_FEATURE_MIDPOINT_CHROMA_SAMPLES_BIT|VK_FORMAT_FEATURE_SAMPLED_IMAGE_YCBCR_CONVERSION_LINEAR_FILTER_BIT:0);
  f->samplerYcbcrConversionComponents={}; // a colour conversion on a picture that is not video makes HarmonyOS throw the picture away
  f->suggestedYcbcrModel=yuv?VK_SAMPLER_YCBCR_MODEL_CONVERSION_YCBCR_709:VK_SAMPLER_YCBCR_MODEL_CONVERSION_RGB_IDENTITY; f->suggestedYcbcrRange=yuv?VK_SAMPLER_YCBCR_RANGE_ITU_NARROW:VK_SAMPLER_YCBCR_RANGE_ITU_FULL; f->suggestedXChromaOffset=f->suggestedYChromaOffset=yuv?VK_CHROMA_LOCATION_MIDPOINT:VK_CHROMA_LOCATION_COSITED_EVEN; } return o->memoryTypeBits?VK_SUCCESS:VK_ERROR_INVALID_EXTERNAL_HANDLE; }
API VkResult x_vkGetMemoryNativeBufferOHOS(VkDevice,const VkMemoryGetNativeBufferInfoOHOS*,OH_NativeBuffer**){ return VK_ERROR_FEATURE_NOT_PRESENT; }
API VkResult x_vkGetSwapchainGrallocUsageOHOS(VkDevice,VkFormat,VkImageUsageFlags,u64*u){ *u=0x100|0x200|8; return VK_SUCCESS; }
// OHOS Flutter's Impeller swapchain (KHRSwapchainImplVK) acquires an image with render_ready,
// waits on render_ready once for an image write barrier, then waits on render_ready a second time
// in Present()'s layout-transition vkQueueSubmit (1 command buffer) on the same queue without re-signaling it.
// Track only semaphores temporarily imported by vkAcquireImageOHOS and forgive at most one duplicate wait on the same queue.
struct AcqSem { VkDevice d; VkSemaphore s; VkQueue q; int st; u64 gen; }; // 0: unused, 1: acquired, 2: consumed once on q
static AcqSem acqs[64]; static u32 acq_at; static int nacq; static u64 acq_gen; static Lock acql;
static void acq_set(VkDevice d,VkSemaphore s){ if(!s)return; acql.lock(); AcqSem*z=nullptr,*old=nullptr; for(auto&e:acqs){ if(e.st&&e.s==s){ e.d=d; e.q=VK_NULL_HANDLE; e.st=1; e.gen=++acq_gen; acql.unlock(); return; } if(!e.st&&!z)z=&e; else if(e.st==2&&!old)old=&e; } AcqSem*e=z?z:old?old:&acqs[acq_at++&63]; if(!e->st)__atomic_add_fetch(&nacq,1,__ATOMIC_ACQ_REL); *e={d,s,VK_NULL_HANDLE,1,++acq_gen}; acql.unlock(); }
static void acq_drop_dev(VkDevice d){ if(!d||!__atomic_load_n(&nacq,__ATOMIC_ACQUIRE))return; acql.lock(); for(auto&e:acqs)if(e.st&&e.d==d){ e={}; __atomic_sub_fetch(&nacq,1,__ATOMIC_ACQ_REL); } acql.unlock(); }
static void acq_clear(VkSemaphore s){ if(!s||!__atomic_load_n(&nacq,__ATOMIC_ACQUIRE))return; acql.lock(); for(auto&e:acqs)if(e.st&&e.s==s){ e={}; __atomic_sub_fetch(&nacq,1,__ATOMIC_ACQ_REL); break; } acql.unlock(); }
static void acq_snap(AcqSem out[64]){ acql.lock(); memcpy(out,acqs,sizeof acqs); acql.unlock(); }
static bool acq_sim_wait(AcqSem snap[64],u64&dirty,VkSemaphore s,VkQueue q){ if(!s)return false; for(int i=0;i<64;i++)if(snap[i].st&&snap[i].s==s){ dirty|=1ull<<i; if(snap[i].st==1){ snap[i].st=2; snap[i].q=q; return false; } bool same=snap[i].st==2&&snap[i].q==q; snap[i].st=0; return same; } return false; }
static void acq_sim_clear(AcqSem snap[64],u64&dirty,VkSemaphore s){ if(!s)return; for(int i=0;i<64;i++)if(snap[i].st&&snap[i].s==s){ snap[i].st=0; dirty|=1ull<<i; return; } }
static void acq_commit(const AcqSem snap[64],u64 dirty){ if(!dirty)return; acql.lock(); for(int i=0;i<64;i++)if(dirty>>i&1){ auto&cur=acqs[i]; if(cur.st&&cur.s==snap[i].s&&cur.gen==snap[i].gen){ if(!snap[i].st){ cur={}; __atomic_sub_fetch(&nacq,1,__ATOMIC_ACQ_REL); } else { cur.st=snap[i].st; cur.q=snap[i].q; cur.gen=++acq_gen; } } } acql.unlock(); }
static void acq_log_drop(){ static u32 dropped; u32 c=__atomic_add_fetch(&dropped,1,__ATOMIC_RELAXED); if(c<=3)LOG(5,"dropping duplicate wait on swapchain acquire semaphore (count=%{public}u)",c); }
static size_t submit_pnext_size(VkStructureType t){ switch((int)t){ case VK_STRUCTURE_TYPE_TIMELINE_SEMAPHORE_SUBMIT_INFO: return sizeof(VkTimelineSemaphoreSubmitInfo); case VK_STRUCTURE_TYPE_DEVICE_GROUP_SUBMIT_INFO: return sizeof(VkDeviceGroupSubmitInfo); case VK_STRUCTURE_TYPE_PROTECTED_SUBMIT_INFO: return sizeof(VkProtectedSubmitInfo); case VK_STRUCTURE_TYPE_PERFORMANCE_QUERY_SUBMIT_INFO_KHR: return sizeof(VkPerformanceQuerySubmitInfoKHR); case VK_STRUCTURE_TYPE_FRAME_BOUNDARY_EXT: return sizeof(VkFrameBoundaryEXT); default: return 0; } }
static bool submit_pnext_wait_ext(const VkBaseInStructure*s){ if((int)s->sType==VK_STRUCTURE_TYPE_TIMELINE_SEMAPHORE_SUBMIT_INFO){ auto*t=(const VkTimelineSemaphoreSubmitInfo*)s; return t->waitSemaphoreValueCount&&t->pWaitSemaphoreValues; } if((int)s->sType==VK_STRUCTURE_TYPE_DEVICE_GROUP_SUBMIT_INFO){ auto*g=(const VkDeviceGroupSubmitInfo*)s; return g->waitSemaphoreCount&&g->pWaitSemaphoreDeviceIndices; } return false; }
static bool add_ok(size_t&a,size_t b){ if(b>~(size_t)0-a)return false; a+=b; return true; }
API VkResult x_vkAcquireImageOHOS(VkDevice d,VkImage,int fd,VkSemaphore s,VkFence f){
  VkResult r=VK_SUCCESS;
  if(!s&&!f){
    if(fd>=0){
      pollfd p={fd,POLLIN,0}; int pr;
      do pr=poll(&p,1,3000); while(pr<0&&errno==EINTR);
      close(fd);
      if(pr==0)return VK_TIMEOUT;
      if(pr<0||(p.revents&(POLLERR|POLLHUP|POLLNVAL)))return VK_ERROR_DEVICE_LOST;
    }
    return VK_SUCCESS;
  }
  int g=s&&f&&fd>=0?fcntl(fd,F_DUPFD_CLOEXEC,0):fd;
  if(s&&f&&fd>=0&&g<0){ close(fd); return VK_ERROR_OUT_OF_HOST_MEMORY; }
  if(s){ VkImportSemaphoreFdInfoKHR i={VK_STRUCTURE_TYPE_IMPORT_SEMAPHORE_FD_INFO_KHR,nullptr,s,VK_SEMAPHORE_IMPORT_TEMPORARY_BIT,VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_SYNC_FD_BIT,g}; r=D_ON(d,vkImportSemaphoreFdKHR)(d,&i); if(!r)acq_set(d,s); else if(g>=0)close(g); }
  if(f){ int q=s?fd:g; VkImportFenceFdInfoKHR i={VK_STRUCTURE_TYPE_IMPORT_FENCE_FD_INFO_KHR,nullptr,f,VK_FENCE_IMPORT_TEMPORARY_BIT,VK_EXTERNAL_FENCE_HANDLE_TYPE_SYNC_FD_BIT,q}; auto fn=D_ON(d,vkImportFenceFdKHR); VkResult z=fn?fn(d,&i):VK_ERROR_DEVICE_LOST; if(z&&q>=0)close(q); if(!r)r=z; }
  return r;
}
API void x_vkDestroySemaphore(VkDevice d,VkSemaphore s,const VkAllocationCallbacks*c){ acq_clear(s); if(auto fn=D_ON(d,vkDestroySemaphore))fn(d,s,c); }
API VkResult x_vkImportSemaphoreFdKHR(VkDevice d,const VkImportSemaphoreFdInfoKHR*i){ auto fn=D_ON(d,vkImportSemaphoreFdKHR); VkResult r=fn?fn(d,i):VK_ERROR_DEVICE_LOST; if(!r&&i)acq_clear(i->semaphore); return r; }
API VkResult x_vkQueueSubmit(VkQueue q,u32 n,const VkSubmitInfo*b,VkFence f){ QLock lk(q); VkDevice d=dev_of(q); auto go=D_ON(d,vkQueueSubmit); if(!go)return VK_ERROR_DEVICE_LOST; if(!n||!b||!__atomic_load_n(&nacq,__ATOMIC_ACQUIRE))return go(q,n,b,f);
  size_t tw=0,ts=0; for(u32 i=0;i<n;i++){ if(!add_ok(tw,b[i].pWaitSemaphores?b[i].waitSemaphoreCount:0)||!add_ok(ts,b[i].pSignalSemaphores?b[i].signalSemaphoreCount:0))return VK_ERROR_OUT_OF_HOST_MEMORY; }
  if(!tw&&!ts)return go(q,n,b,f);
  u8 ds[64]; u8*dr=tw<=64?ds:(u8*)calloc(tw,1); if(!dr)return VK_ERROR_OUT_OF_HOST_MEMORY; bool any=false;
  AcqSem snap[64]; acq_snap(snap); u64 dirty=0;
  size_t o=0; for(u32 i=0;i<n;i++){ u32 wc=b[i].pWaitSemaphores?b[i].waitSemaphoreCount:0; for(u32 j=0;j<wc;j++){ bool d_w=acq_sim_wait(snap,dirty,b[i].pWaitSemaphores[j],q); dr[o+j]=d_w; any|=d_w; } if(b[i].pSignalSemaphores)for(u32 j=0;j<b[i].signalSemaphoreCount;j++)acq_sim_clear(snap,dirty,b[i].pSignalSemaphores[j]); o+=wc; }
  if(!any){ if(dr!=ds)free(dr); VkResult r=go(q,n,b,f); if(!r)acq_commit(snap,dirty); return r; }
  // Pre-scan per-batch pNext chains so caller structs are never mutated in place.
  size_t pbytes=0,tvn=0,dgn=0; u8 bks[16]; u8*bk=n<=16?bks:(u8*)calloc(n,1); if(!bk){ if(dr!=ds)free(dr); return VK_ERROR_OUT_OF_HOST_MEMORY; }
  o=0; bool can_drop=false;
  for(u32 i=0;i<n;i++){ u32 cnt=b[i].pWaitSemaphores?b[i].waitSemaphoreCount:0; bool d_i=false; for(u32 j=0;j<cnt;j++)d_i|=dr[o+j]!=0;
    if(d_i){ const VkBaseInStructure*last=nullptr; for(auto*s=(const VkBaseInStructure*)b[i].pNext;s;s=s->pNext)if(submit_pnext_wait_ext(s))last=s;
      bool ok=true; size_t nb=0,nt=0,nd=0;
      if(last)for(auto*s=(const VkBaseInStructure*)b[i].pNext;s;s=s->pNext){ size_t sz=submit_pnext_size(s->sType); if(!sz){ LOG(5,"keeping submit with unknown pNext sType=%{public}d before wait extension",(int)s->sType); ok=false; break; }
        size_t al=(sz+7)&~(size_t)7; if(!add_ok(nb,al)){ ok=false; break; }
        if((int)s->sType==VK_STRUCTURE_TYPE_TIMELINE_SEMAPHORE_SUBMIT_INFO){ auto*t=(const VkTimelineSemaphoreSubmitInfo*)s; if(t->waitSemaphoreValueCount&&t->pWaitSemaphoreValues&&!add_ok(nt,t->waitSemaphoreValueCount<cnt?t->waitSemaphoreValueCount:cnt)){ ok=false; break; } }
        else if((int)s->sType==VK_STRUCTURE_TYPE_DEVICE_GROUP_SUBMIT_INFO){ auto*g=(const VkDeviceGroupSubmitInfo*)s; if(g->waitSemaphoreCount&&g->pWaitSemaphoreDeviceIndices&&!add_ok(nd,g->waitSemaphoreCount<cnt?g->waitSemaphoreCount:cnt)){ ok=false; break; } }
        if(s==last)break; }
      if(ok&&add_ok(pbytes,nb)&&add_ok(tvn,nt)&&add_ok(dgn,nd)){ bk[i]=last?2:1; can_drop=true; } }
    o+=cnt; }
  if(!can_drop){ if(bk!=bks)free(bk); if(dr!=ds)free(dr); VkResult r=go(q,n,b,f); if(!r)acq_commit(snap,dirty); return r; }
  acq_log_drop();
  VkSubmitInfo sbs[16]; VkSubmitInfo*sb=n<=16?sbs:(VkSubmitInfo*)calloc(n,sizeof *sb);
  VkSemaphore wss[64]; VkSemaphore*ws=tw<=64?wss:(VkSemaphore*)calloc(tw,sizeof *ws);
  VkPipelineStageFlags sms[64]; VkPipelineStageFlags*sm=tw<=64?sms:(VkPipelineStageFlags*)calloc(tw,sizeof *sm);
  alignas(8) u8 pbs[512]; u8*pb=pbytes<=512?pbs:(u8*)calloc(pbytes,1);
  u64 tvs[64]; u64*tv=tvn<=64?tvs:(u64*)calloc(tvn,sizeof *tv);
  u32 dgs[64]; u32*dg=dgn<=64?dgs:(u32*)calloc(dgn,sizeof *dg);
  if(!sb||!ws||!sm||!pb||!tv||!dg){ if(dg!=dgs)free(dg); if(tv!=tvs)free(tv); if(pb!=pbs)free(pb); if(sm!=sms)free(sm); if(ws!=wss)free(ws); if(sb!=sbs)free(sb); if(bk!=bks)free(bk); if(dr!=ds)free(dr); return VK_ERROR_OUT_OF_HOST_MEMORY; }
  o=0; size_t wo=0,po=0,to=0,go_i=0;
  for(u32 i=0;i<n;i++){ sb[i]=b[i]; u32 cnt=b[i].pWaitSemaphores?b[i].waitSemaphoreCount:0;
    if(bk[i]){ u32 k=0; for(u32 j=0;j<cnt;j++)if(!dr[o+j]){ ws[wo+k]=b[i].pWaitSemaphores[j]; sm[wo+k]=b[i].pWaitDstStageMask?b[i].pWaitDstStageMask[j]:0; k++; }
      sb[i].waitSemaphoreCount=k; sb[i].pWaitSemaphores=k?ws+wo:nullptr; sb[i].pWaitDstStageMask=k&&b[i].pWaitDstStageMask?sm+wo:nullptr;
      if(bk[i]==2){ const VkBaseInStructure*last=nullptr; for(auto*s=(const VkBaseInStructure*)b[i].pNext;s;s=s->pNext)if(submit_pnext_wait_ext(s))last=s;
        VkBaseOutStructure*head=nullptr,*prev=nullptr;
        for(auto*s=(const VkBaseInStructure*)b[i].pNext;s;s=s->pNext){ size_t sz=submit_pnext_size(s->sType),al=(sz+7)&~(size_t)7;
          auto*c=(VkBaseOutStructure*)(pb+po); po+=al; memcpy(c,s,sz); c->pNext=(VkBaseOutStructure*)s->pNext;
          if((int)s->sType==VK_STRUCTURE_TYPE_TIMELINE_SEMAPHORE_SUBMIT_INFO){ auto*t=(VkTimelineSemaphoreSubmitInfo*)c; if(t->waitSemaphoreValueCount&&t->pWaitSemaphoreValues){ u32 tn=t->waitSemaphoreValueCount<cnt?t->waitSemaphoreValueCount:cnt,tk=0; for(u32 j=0;j<tn;j++)if(!dr[o+j])tv[to+tk++]=t->pWaitSemaphoreValues[j]; t->waitSemaphoreValueCount=tk; t->pWaitSemaphoreValues=tk?tv+to:nullptr; to+=tk; } }
          else if((int)s->sType==VK_STRUCTURE_TYPE_DEVICE_GROUP_SUBMIT_INFO){ auto*g=(VkDeviceGroupSubmitInfo*)c; if(g->waitSemaphoreCount&&g->pWaitSemaphoreDeviceIndices){ u32 gn=g->waitSemaphoreCount<cnt?g->waitSemaphoreCount:cnt,gk=0; for(u32 j=0;j<gn;j++)if(!dr[o+j])dg[go_i+gk++]=g->pWaitSemaphoreDeviceIndices[j]; g->waitSemaphoreCount=gk; g->pWaitSemaphoreDeviceIndices=gk?dg+go_i:nullptr; go_i+=gk; } }
          if(!head)head=c; if(prev)prev->pNext=c; prev=c; if(s==last)break; }
        sb[i].pNext=head; }
      wo+=k; }
    o+=cnt; }
  VkResult r=go(q,n,sb,f);
  if(dg!=dgs)free(dg); if(tv!=tvs)free(tv); if(pb!=pbs)free(pb); if(sm!=sms)free(sm); if(ws!=wss)free(ws); if(sb!=sbs)free(sb); if(bk!=bks)free(bk); if(dr!=ds)free(dr);
  if(!r)acq_commit(snap,dirty);
  return r; }
API VkResult x_vkQueueSubmit2(VkQueue q,u32 n,const VkSubmitInfo2*b,VkFence f){ QLock lk(q); VkDevice d=dev_of(q); auto go=D_ON(d,vkQueueSubmit2); if(!go)go=D_ON(d,vkQueueSubmit2KHR); if(!go)return VK_ERROR_FEATURE_NOT_PRESENT;
  if(!n||!b||!__atomic_load_n(&nacq,__ATOMIC_ACQUIRE))return go(q,n,b,f);
  size_t tw=0,ts=0; for(u32 i=0;i<n;i++){ if(!add_ok(tw,b[i].pWaitSemaphoreInfos?b[i].waitSemaphoreInfoCount:0)||!add_ok(ts,b[i].pSignalSemaphoreInfos?b[i].signalSemaphoreInfoCount:0))return VK_ERROR_OUT_OF_HOST_MEMORY; }
  if(!tw&&!ts)return go(q,n,b,f);
  u8 ds[64]; u8*dr=tw<=64?ds:(u8*)calloc(tw,1); if(!dr)return VK_ERROR_OUT_OF_HOST_MEMORY; bool any=false;
  AcqSem snap[64]; acq_snap(snap); u64 dirty=0;
  size_t o=0; for(u32 i=0;i<n;i++){ u32 wc=b[i].pWaitSemaphoreInfos?b[i].waitSemaphoreInfoCount:0; for(u32 j=0;j<wc;j++){ bool d_w=acq_sim_wait(snap,dirty,b[i].pWaitSemaphoreInfos[j].semaphore,q); dr[o+j]=d_w; any|=d_w; } if(b[i].pSignalSemaphoreInfos)for(u32 j=0;j<b[i].signalSemaphoreInfoCount;j++)acq_sim_clear(snap,dirty,b[i].pSignalSemaphoreInfos[j].semaphore); o+=wc; }
  if(!any){ if(dr!=ds)free(dr); VkResult r=go(q,n,b,f); if(!r)acq_commit(snap,dirty); return r; }
  acq_log_drop();
  VkSubmitInfo2 sbs[16]; VkSubmitInfo2*sb=n<=16?sbs:(VkSubmitInfo2*)calloc(n,sizeof *sb);
  VkSemaphoreSubmitInfo wis[64]; VkSemaphoreSubmitInfo*wi=tw<=64?wis:(VkSemaphoreSubmitInfo*)calloc(tw,sizeof *wi);
  if(!sb||!wi){ if(wi!=wis)free(wi); if(sb!=sbs)free(sb); if(dr!=ds)free(dr); return VK_ERROR_OUT_OF_HOST_MEMORY; }
  o=0; size_t wo=0;
  for(u32 i=0;i<n;i++){ sb[i]=b[i]; u32 cnt=b[i].pWaitSemaphoreInfos?b[i].waitSemaphoreInfoCount:0; bool d_i=false; for(u32 j=0;j<cnt;j++)d_i|=dr[o+j]!=0;
    if(d_i){ u32 k=0; for(u32 j=0;j<cnt;j++)if(!dr[o+j])wi[wo+k++]=b[i].pWaitSemaphoreInfos[j];
      sb[i].waitSemaphoreInfoCount=k; sb[i].pWaitSemaphoreInfos=k?wi+wo:nullptr; wo+=k; }
    o+=cnt; }
  VkResult r=go(q,n,sb,f);
  if(wi!=wis)free(wi); if(sb!=sbs)free(sb); if(dr!=ds)free(dr);
  if(!r)acq_commit(snap,dirty);
  return r; }
API VkResult x_vkQueueBindSparse(VkQueue q,u32 n,const VkBindSparseInfo*b,VkFence f){ QLock lk(q); VkDevice d=dev_of(q); auto go=D_ON(d,vkQueueBindSparse); if(!go)return VK_ERROR_DEVICE_LOST; if(!n||!b||!__atomic_load_n(&nacq,__ATOMIC_ACQUIRE))return go(q,n,b,f);
  size_t tw=0,ts=0; for(u32 i=0;i<n;i++){ if(!add_ok(tw,b[i].pWaitSemaphores?b[i].waitSemaphoreCount:0)||!add_ok(ts,b[i].pSignalSemaphores?b[i].signalSemaphoreCount:0))return VK_ERROR_OUT_OF_HOST_MEMORY; }
  if(!tw&&!ts)return go(q,n,b,f);
  AcqSem snap[64]; acq_snap(snap); u64 dirty=0;
  for(u32 i=0;i<n;i++){ if(b[i].pWaitSemaphores)for(u32 j=0;j<b[i].waitSemaphoreCount;j++)acq_sim_clear(snap,dirty,b[i].pWaitSemaphores[j]); if(b[i].pSignalSemaphores)for(u32 j=0;j<b[i].signalSemaphoreCount;j++)acq_sim_clear(snap,dirty,b[i].pSignalSemaphores[j]); }
  VkResult r=go(q,n,b,f);
  if(!r)acq_commit(snap,dirty);
  return r; }

// 32 槽释放信号量池提升至文件作用域：设备销毁时同步回收归属该 VkDevice 的信号量，消除 UAF 与句柄复用风险
static VkSemaphore rel_ring[32]; static VkDevice rel_dev[32]; static u32 rel_busy,rel_at; static Lock rel_l;
static void rel_drop_dev(VkDevice d,PFN_vkDestroySemaphore dsem){
  if(!d)return;
  rel_l.lock();
  for(u32 i=0;i<32;i++)if(rel_dev[i]==d){
    if(!(rel_busy&(1u<<i))){
      if(rel_ring[i]&&dsem)dsem(d,rel_ring[i],nullptr);
      rel_ring[i]=VK_NULL_HANDLE; rel_dev[i]=VK_NULL_HANDLE;
    } else {
      rel_dev[i]=VK_NULL_HANDLE;
    }
  }
  rel_l.unlock();
}
API VkResult x_vkQueueSignalReleaseImageOHOS(VkQueue q,u32 n,const VkSemaphore*w,VkImage,int*fd){
  VkPipelineStageFlags st_small[16]; VkPipelineStageFlags*st=st_small;
  if(n>16){ st=(VkPipelineStageFlags*)calloc(n,sizeof(VkPipelineStageFlags)); if(!st)return VK_ERROR_OUT_OF_HOST_MEMORY; }
  for(u32 i=0;i<n;i++)st[i]=VK_PIPELINE_STAGE_ALL_COMMANDS_BIT;
  if(fd)*fd=-1;
  if(w)for(u32 i=0;i<n;i++)acq_clear(w[i]);
  VkDevice d=dev_of(q);
  auto fn_cs=D_ON(d,vkCreateSemaphore);
  auto fn_ds=D_ON(d,vkDestroySemaphore);
  auto fn_qs=D_ON(d,vkQueueSubmit);
  auto fn_gf=D_ON(d,vkGetSemaphoreFdKHR);
  auto fn_wi=D_ON(d,vkQueueWaitIdle);
  if(!fn_qs){ if(st!=st_small)free(st); return VK_ERROR_DEVICE_LOST; }
  VkSemaphore s=VK_NULL_HANDLE; int slot_idx=-1; bool ephemeral=false;
  if(fd&&d&&fn_cs&&fn_gf){
    rel_l.lock();
    for(u32 tries=0;tries<32;tries++){
      u32 idx=(rel_at+tries)&31;
      if(!(rel_busy&(1u<<idx))){
        rel_at=(idx+1)&31; rel_busy|=1u<<idx; slot_idx=(int)idx;
        if(!rel_ring[idx]||rel_dev[idx]!=d){
          if(rel_ring[idx]&&rel_dev[idx]){
            if(auto old_ds=D_ON(rel_dev[idx],vkDestroySemaphore))old_ds(rel_dev[idx],rel_ring[idx],nullptr);
          }
          rel_ring[idx]=VK_NULL_HANDLE; rel_dev[idx]=d;
          VkExportSemaphoreCreateInfo e={VK_STRUCTURE_TYPE_EXPORT_SEMAPHORE_CREATE_INFO,nullptr,VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_SYNC_FD_BIT};
          VkSemaphoreCreateInfo c={VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO,&e,0};
          if(fn_cs(d,&c,nullptr,&rel_ring[idx]))rel_ring[idx]=VK_NULL_HANDLE;
        }
        s=rel_ring[idx];
        break;
      }
    }
    rel_l.unlock();
    if(slot_idx<0){
      VkExportSemaphoreCreateInfo e={VK_STRUCTURE_TYPE_EXPORT_SEMAPHORE_CREATE_INFO,nullptr,VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_SYNC_FD_BIT};
      VkSemaphoreCreateInfo c={VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO,&e,0};
      if(!fn_cs(d,&c,nullptr,&s))ephemeral=true; else s=VK_NULL_HANDLE;
    }
  }
  // 与提交/绑定入口共享同一 16 槽 VkQueue 哈希分片锁，确保同队列严格串行
  VkResult r;
  {
    QLock lk(q);
    VkSubmitInfo b={VK_STRUCTURE_TYPE_SUBMIT_INFO,nullptr,n,w,st,0,nullptr,fd&&s?1u:0u,&s};
    r=fn_qs(q,1,&b,VK_NULL_HANDLE);
    if(!r&&fd){
      if(s){ VkSemaphoreGetFdInfoKHR g={VK_STRUCTURE_TYPE_SEMAPHORE_GET_FD_INFO_KHR,nullptr,s,VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_SYNC_FD_BIT}; r=fn_gf?fn_gf(d,&g,fd):VK_ERROR_FEATURE_NOT_PRESENT; }
      else {
        // 无法导出 release fence 时不可静默放行未完成帧，回退等待队列空闲后再返回 -1 防闪屏撕裂
        static u32 warned;
        if(__atomic_add_fetch(&warned,1,__ATOMIC_RELAXED)<=5)LOG(5,"release image: no semaphore, waiting queue idle");
        if(fn_wi)fn_wi(q);
      }
    }
  }
  if(slot_idx>=0){
    rel_l.lock();
    // 提交或导出失败时信号量可能停留在 signaled 状态，销毁槽位避免污染后续复用（若设备已销毁则不重复调用）
    if(rel_dev[slot_idx]==d){
      if(r&&rel_ring[slot_idx]==s){ if(fn_ds)fn_ds(d,s,nullptr); rel_ring[slot_idx]=VK_NULL_HANDLE; rel_dev[slot_idx]=VK_NULL_HANDLE; }
    } else if(rel_ring[slot_idx]==s&&rel_dev[slot_idx]==VK_NULL_HANDLE){
      if(fn_ds)fn_ds(d,s,nullptr); rel_ring[slot_idx]=VK_NULL_HANDLE;
    }
    rel_busy&=~(1u<<(u32)slot_idx);
    rel_l.unlock();
  }
  else if(ephemeral&&s&&fn_ds)fn_ds(d,s,nullptr);
  if(st!=st_small)free(st);
  return r;
}
API VkResult x_vkSetFrontWindowStatusHUAWEI(VkDevice,void*){ return VK_SUCCESS; }
// ---- instance and device ----
API VkResult x_vkCreateInstance(const VkInstanceCreateInfo*c,const VkAllocationCallbacks*a,VkInstance*o){ if(!load())return VK_ERROR_INCOMPATIBLE_DRIVER; VkResult r=((PFN_vkCreateInstance)tu_gipa(nullptr,"vkCreateInstance"))(c,a,o); if(!r)inst=*o; else LOG(6,"instance: %{public}d",r); return r; }
static const VkExtensionProperties own[]={{"VK_OHOS_native_buffer",11},{"VK_OHOS_external_memory",1}};
static const char*const need[]={"VK_KHR_external_memory_fd","VK_EXT_external_memory_dma_buf","VK_EXT_image_drm_format_modifier","VK_KHR_external_semaphore_fd","VK_KHR_external_fence_fd","VK_KHR_push_descriptor"};
API VkResult x_vkEnumerateDeviceExtensionProperties(VkPhysicalDevice p,const char*layer,u32*n,VkExtensionProperties*o){ auto f=I(vkEnumerateDeviceExtensionProperties); u32 k=0; VkResult r=f(p,layer,&k,nullptr); if(r)return r; VkExtensionProperties*t=(VkExtensionProperties*)calloc(k+2,sizeof(VkExtensionProperties)); if(!t)return VK_ERROR_OUT_OF_HOST_MEMORY; f(p,layer,&k,t); memcpy(t+k,own,sizeof own); k+=2; if(!o)*n=k; else { u32 c=*n<k?*n:k; memcpy(o,t,c*sizeof *t); *n=c; r=c<k?VK_INCOMPLETE:VK_SUCCESS; } free(t); return r; }
API void x_vkGetDeviceQueue(VkDevice d,u32 f,u32 i,VkQueue*q){ if(auto fn=D_ON(d,vkGetDeviceQueue))fn(d,f,i,q); if(q)q_note(*q,d); }
API void x_vkGetDeviceQueue2(VkDevice d,const VkDeviceQueueInfo2*i,VkQueue*q){ if(auto fn=D_ON(d,vkGetDeviceQueue2))fn(d,i,q); if(q)q_note(*q,d); }
// 按 VkDevice 记录光栅化顺序附件访问是否真正可用（扩展已启用且对应颜色附件 feature 已显式开启），未找到的设备安全默认为 false
struct RoDev { VkDevice d; bool ok; }; static RoDev ro_devs[32]; static Lock ro_l;
static bool ro_feat_present(const void*p){
  if(find(p,VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_RASTERIZATION_ORDER_ATTACHMENT_ACCESS_FEATURES_EXT))return true;
  if(auto*f2=(const VkPhysicalDeviceFeatures2*)find(p,VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_FEATURES_2))
    if(find(f2->pNext,VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_RASTERIZATION_ORDER_ATTACHMENT_ACCESS_FEATURES_EXT))return true;
  return false;
}
static bool ro_feat_chain(const void*p){ auto*f=(const VkPhysicalDeviceRasterizationOrderAttachmentAccessFeaturesEXT*)find(p,VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_RASTERIZATION_ORDER_ATTACHMENT_ACCESS_FEATURES_EXT); return f&&f->rasterizationOrderColorAttachmentAccess==VK_TRUE; }
static bool ro_feat_enabled(const void*p){
  // ARM 的 feature 结构体与 sType 均为 EXT 的别名（vulkan_core.h），一个 sType 即可同时识别 EXT/ARM；pEnabledFeatures 仅含核心 VkPhysicalDeviceFeatures（无 pNext），扩展 feature 只在 pNext 链或 VkPhysicalDeviceFeatures2::pNext 链中
  if(ro_feat_chain(p))return true;
  if(auto*f2=(const VkPhysicalDeviceFeatures2*)find(p,VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_FEATURES_2))if(ro_feat_chain(f2->pNext))return true;
  return false;
}
static bool ro_ext_enabled(u32 n,const char*const*names){ for(u32 i=0;i<n;i++)if(!strcmp(names[i],"VK_EXT_rasterization_order_attachment_access")||!strcmp(names[i],"VK_ARM_rasterization_order_attachment_access"))return true; return false; }
static void ro_dev_set(VkDevice d,bool ok){ if(!d)return; ro_l.lock(); RoDev*s=nullptr; for(auto&e:ro_devs){ if(e.d==d){ s=&e; break; } if(!e.d&&!s)s=&e; } if(s){ s->ok=ok; s->d=d; } ro_l.unlock(); }
static void ro_dev_del(VkDevice d){ if(!d)return; ro_l.lock(); for(auto&e:ro_devs)if(e.d==d)e={}; ro_l.unlock(); }
static VkDevice ro_dev_any(){ VkDevice r=VK_NULL_HANDLE; ro_l.lock(); for(auto&e:ro_devs)if(e.d){ r=e.d; break; } ro_l.unlock(); return r; }
static bool ro_dev_ok(VkDevice d){ if(!d)return false; bool ok=false; ro_l.lock(); for(auto&e:ro_devs)if(e.d==d){ ok=e.ok; break; } ro_l.unlock(); return ok; }
API VkResult x_vkCreateDevice(VkPhysicalDevice p,const VkDeviceCreateInfo*c,const VkAllocationCallbacks*a,VkDevice*o){
  // 查询物理设备是否真正支持光栅化顺序颜色附件访问（鸿蒙 DDGR 常未在 pNext 显式传入该 feature，导致之前在骁龙 8E/红米 K90 上 ro_ok 恒为 false、矢量路径随机丢失）
  bool phys_ro=false;
  if(auto gf=I(vkGetPhysicalDeviceFeatures2)?I(vkGetPhysicalDeviceFeatures2):I(vkGetPhysicalDeviceFeatures2KHR)){
    VkPhysicalDeviceRasterizationOrderAttachmentAccessFeaturesEXT rf={VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_RASTERIZATION_ORDER_ATTACHMENT_ACCESS_FEATURES_EXT};
    VkPhysicalDeviceFeatures2 f2={VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_FEATURES_2,&rf};
    gf(p,&f2);
    phys_ro=rf.rasterizationOrderColorAttachmentAccess==VK_TRUE;
  }
  // 枚举物理设备支持的全部扩展，仅在支持时追加 need 扩展，且若仅暴露 VK_ARM_rasterization_order_attachment_access 自动回退映射
  u32 en=0; VkExtensionProperties*ep=nullptr;
  if(auto ef=I(vkEnumerateDeviceExtensionProperties); ef&&!ef(p,nullptr,&en,nullptr)&&en){
    ep=(VkExtensionProperties*)calloc(en,sizeof(VkExtensionProperties));
    if(ep&&ef(p,nullptr,&en,ep)){ free(ep); ep=nullptr; en=0; }
  }
  auto supports=[&](const char*nm){ if(!ep)return true; for(u32 i=0;i<en;i++)if(!strcmp(ep[i].extensionName,nm))return true; return false; };
  bool has_ext_ro=supports("VK_EXT_rasterization_order_attachment_access"),has_arm_ro=supports("VK_ARM_rasterization_order_attachment_access");
  VkDeviceCreateInfo k=*c; const char**e=(const char**)calloc(k.enabledExtensionCount+16,sizeof(char*));
  if(!e){ free(ep); return VK_ERROR_OUT_OF_HOST_MEMORY; }
  u32 n=0;
  for(u32 i=0;i<c->enabledExtensionCount;i++){
    const char*nm=c->ppEnabledExtensionNames[i];
    if(strstr(nm,"_OHOS_")||strstr(nm,"_HUAWEI_"))continue;
    if(!strcmp(nm,"VK_EXT_rasterization_order_attachment_access")&&!has_ext_ro&&has_arm_ro)nm="VK_ARM_rasterization_order_attachment_access";
    e[n++]=nm;
  }
  for(auto*s:need){
    if(!supports(s)){ LOG(5,"device lacks optional %{public}s",s); continue; }
    bool have=false; for(u32 i=0;i<n;i++)have|=!strcmp(e[i],s); if(!have)e[n++]=s;
  }
  // 若物理设备支持且调用方未显式禁用该 feature，主动注入扩展与 feature，并在创建失败时安全回退
  u32 base_n=n;
  const void*base_next=k.pNext;
  bool ro_present=ro_feat_present(k.pNext);
  bool ro_already=ro_feat_enabled(k.pNext);
  bool injected_ext=false,injected_feat=false;
  const char*ro_ext=has_ext_ro?"VK_EXT_rasterization_order_attachment_access":has_arm_ro?"VK_ARM_rasterization_order_attachment_access":nullptr;
  VkPhysicalDeviceRasterizationOrderAttachmentAccessFeaturesEXT ro_feat={
    VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_RASTERIZATION_ORDER_ATTACHMENT_ACCESS_FEATURES_EXT,
    (void*)k.pNext,
    VK_TRUE, VK_FALSE, VK_FALSE
  };
  if(phys_ro&&ro_ext&&(!ro_present||ro_already)){
    if(!ro_ext_enabled(n,e)){ e[n++]=ro_ext; injected_ext=true; }
    if(!ro_present){ k.pNext=&ro_feat; injected_feat=true; }
  }
  free(ep);
  k.enabledExtensionCount=n; k.ppEnabledExtensionNames=e;
  bool ro_ok=ro_ext_enabled(k.enabledExtensionCount,k.ppEnabledExtensionNames)&&(injected_feat||ro_feat_enabled(k.pNext));
  __atomic_store_n(&tu_gdpa,I(vkGetDeviceProcAddr),__ATOMIC_RELEASE);
  VkResult r=I(vkCreateDevice)(p,&k,a,o);
  if(r&&(injected_ext||injected_feat)){
    LOG(5,"vkCreateDevice rejected injected roaa (%{public}d), retrying without injection",r);
    k.enabledExtensionCount=base_n; k.pNext=base_next;
    ro_ok=ro_ext_enabled(k.enabledExtensionCount,k.ppEnabledExtensionNames)&&ro_feat_enabled(k.pNext);
    injected_ext=injected_feat=false;
    r=I(vkCreateDevice)(p,&k,a,o);
  }
  if(!r){
    ro_dev_set(*o,ro_ok);
    LOG(4,"device created: mali=%{public}d roaa=%{public}d (phys=%{public}d inj_ext=%{public}d inj_feat=%{public}d)",
        mali?1:0,ro_ok?1:0,phys_ro?1:0,injected_ext?1:0,injected_feat?1:0);
    VkDevice z=VK_NULL_HANDLE; if(__atomic_compare_exchange_n(&dev0,&z,*o,false,__ATOMIC_ACQ_REL,__ATOMIC_ACQUIRE))__atomic_add_fetch(&dev_gen,1,__ATOMIC_RELEASE);
  }
  else { LOG(6,"device: %{public}d",r); for(u32 i=0;i<k.enabledExtensionCount;i++)LOG(5,"asked for %{public}s",e[i]); }
  free(e); return r;
}
#include "blur.h"
API void x_vkDestroyDevice(VkDevice d,const VkAllocationCallbacks*a){
  auto g=__atomic_load_n(&tu_gdpa,__ATOMIC_ACQUIRE);
  if(!d||!g)return;
  auto dsem=(PFN_vkDestroySemaphore)g(d,"vkDestroySemaphore");
  auto df=(PFN_vkFreeMemory)g(d,"vkFreeMemory");
  auto ddev=(PFN_vkDestroyDevice)g(d,"vkDestroyDevice");
  blur_drop(d,g);
  pic_drop_dev(d,df);
  acq_drop_dev(d);
  rel_drop_dev(d,dsem);
  ro_dev_del(d);
  q_drop_dev(d);
  mem_drop_dev(d);
  dma_bits_drop_dev(d);
  VkDevice exp=d;
  // 若销毁的是当前 dev0，从仍存活的设备中选一个补位，避免多设备进程内其余 D(...) 变 nullptr 触发 SIGSEGV
  if(__atomic_compare_exchange_n(&dev0,&exp,ro_dev_any(),false,__ATOMIC_ACQ_REL,__ATOMIC_RELAXED))
    __atomic_add_fetch(&dev_gen,1,__ATOMIC_RELEASE);
  if(ddev)ddev(d,a);
}
// ---- entry points ----
// A shader that reads the pixel it draws over (an input attachment that is also the target): DDGR counts the edges of its paths that way, triangle over triangle.
// Huawei's GPU keeps their order by itself, others only where the pipeline asks for it; without it icons and other paths vanish.
// 升级为 2048 槽哈希表并移除 n>16 截断：浏览器、平板笔记等大型应用创建大量着色器或批量管线时不再丢失光栅化顺序访问标志
enum { FETCH_CAP=2048, FETCH_MASK=FETCH_CAP-1 };
static VkShaderModule fetchers[FETCH_CAP]; static Lock fetch_l; static int nfetch;
static inline u32 fhash(VkShaderModule m){ u64 v=(u64)m; return (u32)((v>>4)^(v>>15)^(v>>26))&FETCH_MASK; }
static void fetch_add(VkShaderModule m){
  if(!m)return;
  fetch_l.lock();
  u32 h=fhash(m);
  for(u32 i=0;i<FETCH_CAP;i++){
    u32 idx=(h+i)&FETCH_MASK;
    if(fetchers[idx]==m){ fetch_l.unlock(); return; }
    if(!fetchers[idx]){ fetchers[idx]=m; __atomic_add_fetch(&nfetch,1,__ATOMIC_RELEASE); fetch_l.unlock(); return; }
  }
  fetch_l.unlock();
}
static void fetch_del(VkShaderModule m){
  if(!m||!__atomic_load_n(&nfetch,__ATOMIC_ACQUIRE))return;
  fetch_l.lock();
  u32 h=fhash(m);
  for(u32 i=0;i<FETCH_CAP;i++){
    u32 idx=(h+i)&FETCH_MASK;
    if(!fetchers[idx])break;
    if(fetchers[idx]==m){
      fetchers[idx]=VK_NULL_HANDLE;
      __atomic_sub_fetch(&nfetch,1,__ATOMIC_RELEASE);
      // 后向移位修补开放寻址链，防止后续探测提前断链
      u32 hole=idx;
      for(u32 j=(idx+1)&FETCH_MASK;fetchers[j];j=(j+1)&FETCH_MASK){
        u32 ideal=fhash(fetchers[j]);
        if(((j-ideal)&FETCH_MASK)>=((j-hole)&FETCH_MASK)){ fetchers[hole]=fetchers[j]; fetchers[j]=VK_NULL_HANDLE; hole=j; }
      }
      break;
    }
  }
  fetch_l.unlock();
}
static bool fetch_has(VkShaderModule m){
  if(!m||!__atomic_load_n(&nfetch,__ATOMIC_ACQUIRE))return false;
  fetch_l.lock();
  u32 h=fhash(m); bool found=false;
  for(u32 i=0;i<FETCH_CAP;i++){
    u32 idx=(h+i)&FETCH_MASK;
    if(!fetchers[idx])break;
    if(fetchers[idx]==m){ found=true; break; }
  }
  fetch_l.unlock();
  return found;
}
// 按 SPIR-V 指令字长合法步进扫描整个前导声明段，避免非连续 OpCapability 或前导扩展指令截断漏标 InputAttachment(40)
static bool spirv_uses_input_attachment(const VkShaderModuleCreateInfo*c){
  if(!c||!c->pCode||c->codeSize<20)return false;
  size_t words=c->codeSize/4;
  for(size_t i=5;i<words;){
    u32 w=c->pCode[i],len=w>>16,op=w&0xffffu;
    if(!len||i+len>words)break;
    if(op==17&&len>=2&&c->pCode[i+1]==40)return true; // OpCapability InputAttachment
    // 仅在 SPIR-V 头部声明段（含 SourceContinued/ModuleProcessed 等前导指令）内继续步进
    if(op!=17&&op!=10&&op!=11&&op!=14&&op!=15&&op!=16&&op!=2&&op!=3&&op!=4&&op!=5&&op!=6&&op!=7&&op!=8&&op!=330&&op!=331)break;
    i+=len;
  }
  return false;
}
API VkResult x_vkCreateShaderModule(VkDevice d,const VkShaderModuleCreateInfo*c,const VkAllocationCallbacks*a,VkShaderModule*o){
  VkResult r=D_ON(d,vkCreateShaderModule)(d,c,a,o);
  if(!r&&spirv_uses_input_attachment(c))fetch_add(*o);
  return r;
}
API void x_vkDestroyShaderModule(VkDevice d,VkShaderModule m,const VkAllocationCallbacks*a){ fetch_del(m); if(auto fn=D_ON(d,vkDestroyShaderModule))fn(d,m,a); }
API VkResult x_vkCreateGraphicsPipelines(VkDevice d,VkPipelineCache pc,u32 n,const VkGraphicsPipelineCreateInfo*ci,const VkAllocationCallbacks*a,VkPipeline*o){
  auto fn=D_ON(d,vkCreateGraphicsPipelines); if(!fn)return VK_ERROR_DEVICE_LOST;
  if(!n||!__atomic_load_n(&nfetch,__ATOMIC_ACQUIRE))return fn(d,pc,n,ci,a,o);
  if(!ro_dev_ok(d)){
    static u32 warned;
    if(__atomic_add_fetch(&warned,1,__ATOMIC_RELAXED)<=3)LOG(5,"rasterization order attachment access unavailable on device (mali=%{public}d)",mali?1:0);
    return fn(d,pc,n,ci,a,o);
  }
  VkGraphicsPipelineCreateInfo k_stk[16]; VkPipelineColorBlendStateCreateInfo b_stk[16];
  VkGraphicsPipelineCreateInfo*k=n<=16?k_stk:(VkGraphicsPipelineCreateInfo*)calloc(n,sizeof(*k));
  VkPipelineColorBlendStateCreateInfo*b=n<=16?b_stk:(VkPipelineColorBlendStateCreateInfo*)calloc(n,sizeof(*b));
  if(!k||!b){ if(k!=k_stk)free(k); if(b!=b_stk)free(b); return fn(d,pc,n,ci,a,o); }
  bool patched=false;
  for(u32 i=0;i<n;i++){
    k[i]=ci[i]; bool reads=false;
    for(u32 j=0;j<k[i].stageCount&&!reads;j++)if(k[i].pStages[j].stage==VK_SHADER_STAGE_FRAGMENT_BIT&&fetch_has(k[i].pStages[j].module))reads=true;
    if(reads&&k[i].pColorBlendState){ b[i]=*k[i].pColorBlendState; b[i].flags|=VK_PIPELINE_COLOR_BLEND_STATE_CREATE_RASTERIZATION_ORDER_ATTACHMENT_ACCESS_BIT_EXT; k[i].pColorBlendState=&b[i]; patched=true; }
  }
  VkResult r=fn(d,pc,n,patched?k:ci,a,o);
  if(k!=k_stk)free(k); if(b!=b_stk)free(b);
  return r;
}

// Smaller and smaller copies of a picture (its mip levels): DDGR halves the sides until both are 0, although a side is never less than 1. For a picture of 150 x 1250 the ninth level is asked for as 0 x 4.
// Turnip takes the last column to be 0-1, the GPU writes 16384 pixels a row far behind the picture and hangs, and with it HarmonyOS' whole screen (the clock's list did it). A side of 0 becomes 1; what cannot be put right is left out.
static bool thick(VkOffset3D*o){ if(o[0].x==o[1].x){ if(o[0].x)return false; o[1].x=1; } if(o[0].y==o[1].y){ if(o[0].y)return false; o[1].y=1; } return true; }
template<class R> static bool thin(const R*r,u32 n){ auto none=[](const VkOffset3D*o){ return o[0].x==o[1].x||o[0].y==o[1].y; }; for(u32 i=0;i<n;i++)if(none(r[i].srcOffsets)||none(r[i].dstOffsets))return true; return false; }
API void x_vkCmdBlitImage(VkCommandBuffer c,VkImage s,VkImageLayout sl,VkImage t,VkImageLayout tl,u32 n,const VkImageBlit*r,VkFilter f){ if(!thin(r,n)){ D(vkCmdBlitImage)(c,s,sl,t,tl,n,r,f); return; } for(u32 i=0;i<n;i++){ VkImageBlit k=r[i]; if(thick(k.srcOffsets)&&thick(k.dstOffsets))D(vkCmdBlitImage)(c,s,sl,t,tl,1,&k,f); } }
API void x_vkCmdBlitImage2(VkCommandBuffer c,const VkBlitImageInfo2*b){ auto go=D(vkCmdBlitImage2); if(!go)go=D(vkCmdBlitImage2KHR); if(!thin(b->pRegions,b->regionCount)){ go(c,b); return; } for(u32 i=0;i<b->regionCount;i++){ VkImageBlit2 k=b->pRegions[i]; VkBlitImageInfo2 o=*b; o.regionCount=1; o.pRegions=&k; if(thick(k.srcOffsets)&&thick(k.dstOffsets))go(c,&o); } }

struct Ent { const char*n; PFN_vkVoidFunction f; };
#define E(n) {#n,(PFN_vkVoidFunction)x_##n}
static VKAPI_ATTR PFN_vkVoidFunction x_vkGetInstanceProcAddr(VkInstance,const char*n); static VKAPI_ATTR PFN_vkVoidFunction x_vkGetDeviceProcAddr(VkDevice,const char*n);
// 0 for the renderer, because with a tile size it leaves out everything between several changed places and counts on an addition of Huawei's to keep it.
// When the clock and the text cursor changed together, the box around both lost its icons, texts and windows.
API void x_vkGetRenderAreaGranularity(VkDevice d,VkRenderPass p,VkExtent2D*g){
  static int rs=-1;
  int v=__atomic_load_n(&rs,__ATOMIC_ACQUIRE);
  if(v<0){
    const char*force=getenv("MSH_GRANULARITY_ZERO");
    if(force&&force[0]=='1')v=1;
    else {
      char b[256]; int f=open("/proc/self/cmdline",O_RDONLY|O_CLOEXEC),n=f<0?0:(int)read(f,b,255);
      if(f>=0)close(f);
      // 替换 cmdline 中的 NUL 分隔符，避免截断导致后续参数或进程名漏匹配（来自上游 #184）
      for(int i=0;i<n;i++)if(!b[i])b[i]=' ';
      b[n>0?n:0]=0;
      v=(strstr(b,"render_service")!=nullptr||strstr(b,"sceneboard")!=nullptr)?1:0;
    }
    __atomic_store_n(&rs,v,__ATOMIC_RELEASE);
  }
  if(v)*g={0,0}; else if(auto fn=D_ON(d,vkGetRenderAreaGranularity))fn(d,p,g); else *g={0,0};
}
static const Ent mine[]={E(vkGetInstanceProcAddr),E(vkGetRenderAreaGranularity),E(vkGetDeviceProcAddr),E(vkCreateInstance),E(vkCreateDevice),E(vkDestroyDevice),E(vkGetDeviceQueue),E(vkGetDeviceQueue2),E(vkEnumerateDeviceExtensionProperties),E(vkGetPhysicalDeviceImageFormatProperties2),{"vkGetPhysicalDeviceImageFormatProperties2KHR",(PFN_vkVoidFunction)x_vkGetPhysicalDeviceImageFormatProperties2},E(vkAllocateMemory),E(vkFreeMemory),E(vkCreateImage),E(vkDestroyImage),E(vkBindImageMemory),E(vkBindImageMemory2),{"vkBindImageMemory2KHR",(PFN_vkVoidFunction)x_vkBindImageMemory2},E(vkCreateImageView),E(vkCreateSamplerYcbcrConversion),{"vkCreateSamplerYcbcrConversionKHR",(PFN_vkVoidFunction)x_vkCreateSamplerYcbcrConversion},
 E(vkQueryHpsEffectTypeHUAWEI),E(vkGetBlurImageSizeHUAWEI),E(vkCmdDrawImageEffectHUAWEI),E(vkCmdBeginRenderPass),E(vkCmdBeginRenderPass2),{"vkCmdBeginRenderPass2KHR",(PFN_vkVoidFunction)x_vkCmdBeginRenderPass2},E(vkBeginCommandBuffer),E(vkEndCommandBuffer),E(vkCmdPushConstants),E(vkCmdBindDescriptorSets),E(vkCreateRenderPass),E(vkCreateRenderPass2),{"vkCreateRenderPass2KHR",(PFN_vkVoidFunction)x_vkCreateRenderPass2},E(vkDestroyRenderPass),E(vkCmdBindPipeline),E(vkCmdSetViewport),E(vkCmdSetScissor),E(vkCreateShaderModule),E(vkDestroyShaderModule),E(vkCreateGraphicsPipelines),E(vkCmdBlitImage),E(vkCmdBlitImage2),{"vkCmdBlitImage2KHR",(PFN_vkVoidFunction)x_vkCmdBlitImage2},E(vkDestroySemaphore),E(vkImportSemaphoreFdKHR),E(vkQueueSubmit),E(vkQueueSubmit2),{"vkQueueSubmit2KHR",(PFN_vkVoidFunction)x_vkQueueSubmit2},E(vkQueueBindSparse),E(vkGetNativeBufferPropertiesOHOS),E(vkGetMemoryNativeBufferOHOS),E(vkGetSwapchainGrallocUsageOHOS),E(vkAcquireImageOHOS),E(vkQueueSignalReleaseImageOHOS),E(vkSetFrontWindowStatusHUAWEI)};
static PFN_vkVoidFunction look(const char*n){
  if(n[0]!='v'||n[1]!='k')return nullptr;
  char c=n[2];
  // 拦截表首字母仅含 A/B/C/D/E/F/G/I/Q/S，其余直接跳过
  if(c!='A'&&c!='B'&&c!='C'&&c!='D'&&c!='E'&&c!='F'&&c!='G'&&c!='I'&&c!='Q'&&c!='S')return nullptr;
  for(auto&e:mine)if(e.n[2]==c&&!strcmp(e.n+3,n+3))return e.f;
  return nullptr;
}
static VKAPI_ATTR PFN_vkVoidFunction x_vkGetInstanceProcAddr(VkInstance i,const char*n){ if(!n||!load())return nullptr; if(auto f=look(n))return f; return tu_gipa(i,n); }
static VKAPI_ATTR PFN_vkVoidFunction x_vkGetDeviceProcAddr(VkDevice d,const char*n){ if(!n)return nullptr; if(auto f=look(n))return f; auto gd=__atomic_load_n(&tu_gdpa,__ATOMIC_ACQUIRE); if(!gd){ gd=I(vkGetDeviceProcAddr); __atomic_store_n(&tu_gdpa,gd,__ATOMIC_RELEASE); } return gd?gd(d,n):nullptr; }
EXPORT PFN_vkVoidFunction vk_icdGetInstanceProcAddr(VkInstance i,const char*n){ return x_vkGetInstanceProcAddr(i,n); }
EXPORT PFN_vkVoidFunction vk_icdGetPhysicalDeviceProcAddr(VkInstance i,const char*n){ if(!load())return nullptr; if(!strncmp(n,"vkGetPhysicalDevice",19)||!strcmp(n,"vkEnumerateDeviceExtensionProperties")||!strcmp(n,"vkCreateDevice"))if(auto f=look(n))return f; return tu_gpdpa?tu_gpdpa(i,n):nullptr; }
EXPORT VkResult vk_icdNegotiateLoaderICDInterfaceVersion(u32*v){ if(*v>5)*v=5; return VK_SUCCESS; }
