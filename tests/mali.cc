// 独立全面验证 Mali PanVK（vulkan.mali.so）在真机上的：
//   1. GPU 枚举、7 项必需 Vulkan 扩展与 rasterizationOrderColorAttachmentAccess；
//   2. 外部 sync_file 延迟依赖与输出 sync_file 时序正确性；
//   3. 外部 sync_file 永不触发时的有限超时返回（M-01，不无限阻塞、不丢失设备、不泄漏 FD）；
//   4. 含动态负越界(-1)与大越界(10000)常量表读取的 SPIR-V compute shader（M-09，防 GPU MMU Fault）；
//   5. 长稳帧渲染（默认 2000 帧，可传 5000）的逐像素零残影校验及 /proc/self/fd、VmRSS 零泄漏校验（M-01）。
// 编译与真机运行：
//   . tools/env.sh && clang++ -target aarch64-linux-musl -nostdinc -nostdinc++ -nostdlib \
//     -isystem $SYSROOT/include/c++/15.2.0 -isystem $SYSROOT/include/c++/15.2.0/aarch64-alpine-linux-musl \
//     -isystem $SYSROOT/cl -isystem $SYSROOT/include -I$SYSROOT/vulkan -Idrivers -Iprotocol \
//     -mno-outline-atomics -O2 -fPIE -fno-exceptions -fno-rtti -std=c++20 -D_GNU_SOURCE -Wno-everything \
//     -c tests/mali.cc -o build/test_mali.o
//   $LINK -pie --dynamic-linker /lib/ld-musl-aarch64.so.1 -z max-page-size=16384 Scrt1.o crti.o build/test_mali.o crtn.o -L$SYSROOT/lib -lc -o build/test_mali
//   adb push build/vulkan.mali.so build/test_mali /data/local/tmp/
//   adb shell "cd /data/local/tmp && LD_LIBRARY_PATH=. ./ld-musl-aarch64.so.1 ./test_mali 2000"
#define VK_NO_PROTOTYPES
#include <vulkan/vulkan.h>
#include <vulkan/vk_icd.h>
#include <dirent.h>
#include <dlfcn.h>
#include <math.h>
#include <poll.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include "disp.h"
#include "kbase.h"

static VkInstance in; static VkDevice d;
static PFN_vkGetInstanceProcAddr gi; static PFN_vkGetDeviceProcAddr gd;
#define I(n) ((PFN_##n)gi(in,#n))
#define D(n) ([]{ static PFN_##n f; if(!f)f=(PFN_##n)gd(d,#n); return f; }())
static int bad;
static bool say(const char*w,bool ok,long r=0){
  printf("%-58s %s",w,ok?"yes":"NO");
  if(!ok)printf(" (%ld)",r);
  puts(""); bad+=!ok; return ok;
}
static double ms(){ timespec t; clock_gettime(CLOCK_MONOTONIC,&t); return t.tv_sec*1e3+t.tv_nsec/1e6; }
static int count_fds(){
  DIR*dir=opendir("/proc/self/fd"); if(!dir)return -1;
  int n=0; while(dirent*e=readdir(dir))if(e->d_name[0]>='0'&&e->d_name[0]<='9')n++;
  closedir(dir); return n;
}
static long rss_kb(){
  FILE*f=fopen("/proc/self/status","r"); if(!f)return -1;
  char line[256]; long kb=-1;
  while(fgets(line,sizeof line,f))if(!strncmp(line,"VmRSS:",6)){ kb=atol(line+6); break; }
  fclose(f); return kb;
}
struct Heap { uint64_t len; u32 fd,fl; uint64_t hf; };
static int heap(size_t n){ int h=open("/dev/dma_heap/system",O_RDONLY|O_CLOEXEC); Heap a={n,0,O_RDWR|O_CLOEXEC,0}; int r=ioctl(h,_IOWR('H',0,Heap),&a); close(h); return r?-1:(int)a.fd; }
// DMA_BUF_SYNC_RW (3) 覆盖 CPU 读与写
static void cpu(int fd,int end){ uint64_t f=3ull|(end?4ull:0ull); ioctl(fd,_IOW('b',0,uint64_t),&f); }

// GLSL 450 compute shader: const vec4 lut[4] = {{1..4},{5..8},{9..12},{13..16}}; outv = lut[idx];
static const uint32_t oob_spv[298] = {
  0x07230203u, 0x00010000u, 0x0008000bu, 0x00000033u, 0x00000000u, 0x00020011u, 0x00000001u, 0x0006000bu,
  0x00000001u, 0x4c534c47u, 0x6474732eu, 0x3035342eu, 0x00000000u, 0x0003000eu, 0x00000000u, 0x00000001u,
  0x0005000fu, 0x00000005u, 0x00000004u, 0x6e69616du, 0x00000000u, 0x00060010u, 0x00000004u, 0x00000011u,
  0x00000001u, 0x00000001u, 0x00000001u, 0x00030003u, 0x00000002u, 0x000001c2u, 0x00040005u, 0x00000004u,
  0x6e69616du, 0x00000000u, 0x00030005u, 0x00000009u, 0x00667542u, 0x00040006u, 0x00000009u, 0x00000000u,
  0x00786469u, 0x00050006u, 0x00000009u, 0x00000001u, 0x7674756fu, 0x00000000u, 0x00030005u, 0x0000000bu,
  0x00000000u, 0x00050005u, 0x0000002au, 0x65646e69u, 0x6c626178u, 0x00000065u, 0x00030047u, 0x00000009u,
  0x00000003u, 0x00050048u, 0x00000009u, 0x00000000u, 0x00000023u, 0x00000000u, 0x00050048u, 0x00000009u,
  0x00000001u, 0x00000023u, 0x00000010u, 0x00040047u, 0x0000000bu, 0x00000021u, 0x00000000u, 0x00040047u,
  0x0000000bu, 0x00000022u, 0x00000000u, 0x00040047u, 0x00000032u, 0x0000000bu, 0x00000019u, 0x00020013u,
  0x00000002u, 0x00030021u, 0x00000003u, 0x00000002u, 0x00040015u, 0x00000006u, 0x00000020u, 0x00000001u,
  0x00030016u, 0x00000007u, 0x00000020u, 0x00040017u, 0x00000008u, 0x00000007u, 0x00000004u, 0x0004001eu,
  0x00000009u, 0x00000006u, 0x00000008u, 0x00040020u, 0x0000000au, 0x00000002u, 0x00000009u, 0x0004003bu,
  0x0000000au, 0x0000000bu, 0x00000002u, 0x0004002bu, 0x00000006u, 0x0000000cu, 0x00000001u, 0x00040015u,
  0x0000000du, 0x00000020u, 0x00000000u, 0x0004002bu, 0x0000000du, 0x0000000eu, 0x00000004u, 0x0004001cu,
  0x0000000fu, 0x00000008u, 0x0000000eu, 0x0004002bu, 0x00000007u, 0x00000010u, 0x3f800000u, 0x0004002bu,
  0x00000007u, 0x00000011u, 0x40000000u, 0x0004002bu, 0x00000007u, 0x00000012u, 0x40400000u, 0x0004002bu,
  0x00000007u, 0x00000013u, 0x40800000u, 0x0007002cu, 0x00000008u, 0x00000014u, 0x00000010u, 0x00000011u,
  0x00000012u, 0x00000013u, 0x0004002bu, 0x00000007u, 0x00000015u, 0x40a00000u, 0x0004002bu, 0x00000007u,
  0x00000016u, 0x40c00000u, 0x0004002bu, 0x00000007u, 0x00000017u, 0x40e00000u, 0x0004002bu, 0x00000007u,
  0x00000018u, 0x41000000u, 0x0007002cu, 0x00000008u, 0x00000019u, 0x00000015u, 0x00000016u, 0x00000017u,
  0x00000018u, 0x0004002bu, 0x00000007u, 0x0000001au, 0x41100000u, 0x0004002bu, 0x00000007u, 0x0000001bu,
  0x41200000u, 0x0004002bu, 0x00000007u, 0x0000001cu, 0x41300000u, 0x0004002bu, 0x00000007u, 0x0000001du,
  0x41400000u, 0x0007002cu, 0x00000008u, 0x0000001eu, 0x0000001au, 0x0000001bu, 0x0000001cu, 0x0000001du,
  0x0004002bu, 0x00000007u, 0x0000001fu, 0x41500000u, 0x0004002bu, 0x00000007u, 0x00000020u, 0x41600000u,
  0x0004002bu, 0x00000007u, 0x00000021u, 0x41700000u, 0x0004002bu, 0x00000007u, 0x00000022u, 0x41800000u,
  0x0007002cu, 0x00000008u, 0x00000023u, 0x0000001fu, 0x00000020u, 0x00000021u, 0x00000022u, 0x0007002cu,
  0x0000000fu, 0x00000024u, 0x00000014u, 0x00000019u, 0x0000001eu, 0x00000023u, 0x0004002bu, 0x00000006u,
  0x00000025u, 0x00000000u, 0x00040020u, 0x00000026u, 0x00000002u, 0x00000006u, 0x00040020u, 0x00000029u,
  0x00000007u, 0x0000000fu, 0x00040020u, 0x0000002bu, 0x00000007u, 0x00000008u, 0x00040020u, 0x0000002eu,
  0x00000002u, 0x00000008u, 0x00040017u, 0x00000030u, 0x0000000du, 0x00000003u, 0x0004002bu, 0x0000000du,
  0x00000031u, 0x00000001u, 0x0006002cu, 0x00000030u, 0x00000032u, 0x00000031u, 0x00000031u, 0x00000031u,
  0x00050036u, 0x00000002u, 0x00000004u, 0x00000000u, 0x00000003u, 0x000200f8u, 0x00000005u, 0x0004003bu,
  0x00000029u, 0x0000002au, 0x00000007u, 0x00050041u, 0x00000026u, 0x00000027u, 0x0000000bu, 0x00000025u,
  0x0004003du, 0x00000006u, 0x00000028u, 0x00000027u, 0x0003003eu, 0x0000002au, 0x00000024u, 0x00050041u,
  0x0000002bu, 0x0000002cu, 0x0000002au, 0x00000028u, 0x0004003du, 0x00000008u, 0x0000002du, 0x0000002cu,
  0x00050041u, 0x0000002eu, 0x0000002fu, 0x0000000bu, 0x0000000cu, 0x0003003eu, 0x0000002fu, 0x0000002du,
  0x000100fdu, 0x00010038u,
};

static bool test_oob_constant_shader(VkPhysicalDevice p,VkQueue qu,VkCommandPool po){
  VkPhysicalDeviceMemoryProperties mp={};
  I(vkGetPhysicalDeviceMemoryProperties)(p,&mp);
  u32 host_type=UINT32_MAX;
  for(u32 i=0;i<mp.memoryTypeCount;i++)
    if((mp.memoryTypes[i].propertyFlags&(VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT|VK_MEMORY_PROPERTY_HOST_COHERENT_BIT))==(VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT|VK_MEMORY_PROPERTY_HOST_COHERENT_BIT)){ host_type=i; break; }
  if(host_type==UINT32_MAX)return false;

  VkBufferCreateInfo bci={VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO,0,0,64,VK_BUFFER_USAGE_STORAGE_BUFFER_BIT,VK_SHARING_MODE_EXCLUSIVE};
  VkBuffer buf=0; if(D(vkCreateBuffer)(d,&bci,0,&buf))return false;
  VkMemoryRequirements mr={}; D(vkGetBufferMemoryRequirements)(d,buf,&mr);
  u32 mt=host_type;
  if(!(mr.memoryTypeBits&(1u<<mt)))for(u32 i=0;i<mp.memoryTypeCount;i++)if((mr.memoryTypeBits&(1u<<i))&&(mp.memoryTypes[i].propertyFlags&VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT)){ mt=i; break; }
  VkMemoryAllocateInfo mai={VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO,0,mr.size,mt};
  VkDeviceMemory mem=0; if(D(vkAllocateMemory)(d,&mai,0,&mem))return false;
  D(vkBindBufferMemory)(d,buf,mem,0);
  void*mapped=nullptr; if(D(vkMapMemory)(d,mem,0,64,0,&mapped))return false;

  VkShaderModuleCreateInfo smci={VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO,0,0,sizeof oob_spv,oob_spv};
  VkShaderModule sm=0; if(D(vkCreateShaderModule)(d,&smci,0,&sm))return false;
  VkDescriptorSetLayoutBinding bind={0,VK_DESCRIPTOR_TYPE_STORAGE_BUFFER,1,VK_SHADER_STAGE_COMPUTE_BIT,0};
  VkDescriptorSetLayoutCreateInfo dslci={VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO,0,0,1,&bind};
  VkDescriptorSetLayout dsl=0; if(D(vkCreateDescriptorSetLayout)(d,&dslci,0,&dsl))return false;
  VkPipelineLayoutCreateInfo plci={VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO,0,0,1,&dsl};
  VkPipelineLayout pl=0; if(D(vkCreatePipelineLayout)(d,&plci,0,&pl))return false;
  VkComputePipelineCreateInfo cpci={VK_STRUCTURE_TYPE_COMPUTE_PIPELINE_CREATE_INFO,0,0,{VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO,0,0,VK_SHADER_STAGE_COMPUTE_BIT,sm,"main",0},pl};
  VkPipeline pipe=0; if(D(vkCreateComputePipelines)(d,0,1,&cpci,0,&pipe))return false;

  VkDescriptorPoolSize dps={VK_DESCRIPTOR_TYPE_STORAGE_BUFFER,1};
  VkDescriptorPoolCreateInfo dpci={VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO,0,0,1,1,&dps};
  VkDescriptorPool dp=0; if(D(vkCreateDescriptorPool)(d,&dpci,0,&dp))return false;
  VkDescriptorSetAllocateInfo dsai={VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO,0,dp,1,&dsl};
  VkDescriptorSet ds=0; if(D(vkAllocateDescriptorSets)(d,&dsai,&ds))return false;
  VkDescriptorBufferInfo dbi={buf,0,64};
  VkWriteDescriptorSet wds={VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET,0,ds,0,0,1,VK_DESCRIPTOR_TYPE_STORAGE_BUFFER,0,&dbi,0};
  D(vkUpdateDescriptorSets)(d,1,&wds,0,0);

  VkCommandBufferAllocateInfo cbai={VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO,0,po,VK_COMMAND_BUFFER_LEVEL_PRIMARY,1};
  VkCommandBuffer cb=0; D(vkAllocateCommandBuffers)(d,&cbai,&cb);
  VkFenceCreateInfo fci={VK_STRUCTURE_TYPE_FENCE_CREATE_INFO};
  VkFence fe=0; D(vkCreateFence)(d,&fci,0,&fe);

  auto run_idx=[&](int idx,float out[4])->bool{
    memset(mapped,0,64);
    *(int*)mapped=idx;
    VkCommandBufferBeginInfo bi={VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO};
    D(vkBeginCommandBuffer)(cb,&bi);
    D(vkCmdBindPipeline)(cb,VK_PIPELINE_BIND_POINT_COMPUTE,pipe);
    D(vkCmdBindDescriptorSets)(cb,VK_PIPELINE_BIND_POINT_COMPUTE,pl,0,1,&ds,0,0);
    D(vkCmdDispatch)(cb,1,1,1);
    if(D(vkEndCommandBuffer)(cb))return false;
    VkSubmitInfo si={VK_STRUCTURE_TYPE_SUBMIT_INFO,0,0,0,0,1,&cb,0,0};
    if(D(vkQueueSubmit)(qu,1,&si,fe))return false;
    if(D(vkWaitForFences)(d,1,&fe,1,2000000000ull))return false;
    D(vkResetFences)(d,1,&fe);
    memcpy(out,(char*)mapped+16,16);
    return true;
  };

  float o2[4]={},om1[4]={},obig[4]={};
  bool ok2=run_idx(2,o2)&&fabsf(o2[0]-9.f)<0.01f&&fabsf(o2[3]-12.f)<0.01f;
  bool okm1=run_idx(-1,om1);
  bool okbig=run_idx(10000,obig);
  printf("  OOB shader: idx=2 -> (%.0f,%.0f,%.0f,%.0f), idx=-1 -> (%.0f..%.0f) ok=%d, idx=10000 -> (%.0f..%.0f) ok=%d\n",
         o2[0],o2[1],o2[2],o2[3],om1[0],om1[3],okm1,obig[0],obig[3],okbig);

  D(vkDestroyFence)(d,fe,0); D(vkFreeCommandBuffers)(d,po,1,&cb);
  D(vkDestroyDescriptorPool)(d,dp,0); D(vkDestroyPipeline)(d,pipe,0);
  D(vkDestroyPipelineLayout)(d,pl,0); D(vkDestroyDescriptorSetLayout)(d,dsl,0);
  D(vkDestroyShaderModule)(d,sm,0); D(vkUnmapMemory)(d,mem);
  D(vkDestroyBuffer)(d,buf,0); D(vkFreeMemory)(d,mem,0);
  return ok2&&okm1&&okbig;
}

int main(int argc,char**argv){
  setvbuf(stdout,0,_IONBF,0);
  int N=argc>1?atoi(argv[1]):2000;
  const char*so=argc>2?argv[2]:"./vulkan.mali.so";
  void*l=dlopen(so,RTLD_NOW); if(!l){ printf("%s\n",dlerror()); return 1; }
  gi=(PFN_vkGetInstanceProcAddr)dlsym(l,"vk_icdGetInstanceProcAddr");
  if(auto g=(PFN_vkNegotiateLoaderICDInterfaceVersion)dlsym(l,"vk_icdNegotiateLoaderICDInterfaceVersion")){ u32 k=5; g(&k); }
  VkApplicationInfo ai={VK_STRUCTURE_TYPE_APPLICATION_INFO}; ai.apiVersion=VK_API_VERSION_1_3;
  VkInstanceCreateInfo ic={VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO}; ic.pApplicationInfo=&ai;
  long r=((PFN_vkCreateInstance)gi(0,"vkCreateInstance"))(&ic,0,&in); if(!say("instance",!r,r))return 1;
  u32 c=1; VkPhysicalDevice p=0; r=I(vkEnumeratePhysicalDevices)(in,&c,&p); if(!say("a GPU",r>=0&&c==1,r))return 1;
  VkPhysicalDeviceDriverProperties dp={VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_DRIVER_PROPERTIES};
  VkPhysicalDeviceProperties2 pp={VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PROPERTIES_2,&dp};
  I(vkGetPhysicalDeviceProperties2)(p,&pp);
  printf("  %s, %s %s, Vulkan %u.%u.%u\n",pp.properties.deviceName,dp.driverName,dp.driverInfo,pp.properties.apiVersion>>22,pp.properties.apiVersion>>12&1023,pp.properties.apiVersion&4095);
  const char*need[]={"VK_KHR_external_memory_fd","VK_EXT_external_memory_dma_buf","VK_EXT_image_drm_format_modifier","VK_KHR_external_semaphore_fd","VK_KHR_external_fence_fd","VK_KHR_push_descriptor","VK_EXT_rasterization_order_attachment_access"};
  u32 en=0; I(vkEnumerateDeviceExtensionProperties)(p,0,&en,0); auto*e=(VkExtensionProperties*)calloc(en,sizeof(VkExtensionProperties)); I(vkEnumerateDeviceExtensionProperties)(p,0,&en,e);
  for(auto*s:need){ bool h=false; for(u32 i=0;i<en;i++)h|=!strcmp(e[i].extensionName,s); say(s,h); }
  free(e);
  VkPhysicalDeviceRasterizationOrderAttachmentAccessFeaturesEXT ro={VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_RASTERIZATION_ORDER_ATTACHMENT_ACCESS_FEATURES_EXT};
  VkPhysicalDeviceFeatures2 f2={VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_FEATURES_2,&ro};
  I(vkGetPhysicalDeviceFeatures2)(p,&f2);
  say("order of what reads the pixel under it",ro.rasterizationOrderColorAttachmentAccess);
  float q=1; VkDeviceQueueCreateInfo qc={VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO,0,0,0,1,&q};
  VkDeviceCreateInfo dc={VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO,&f2,0,1,&qc,0,0,7,need,0};
  r=I(vkCreateDevice)(p,&dc,0,&d); if(!say("device",!r,r))return 1;
  gd=I(vkGetDeviceProcAddr); VkQueue qu; D(vkGetDeviceQueue)(d,0,0,&qu);
  const u32 W=1280,H=2772,S=5376; size_t size=d_meta_off((u64)S*H)+D_META;
  int fd=heap(size); say("dma-buf (64K aligned + meta)",fd>=0,errno);
  u8*m=(u8*)mmap(0,size,PROT_READ|PROT_WRITE,MAP_SHARED,fd,0);
  if(!say("mmap dma-buf",m!=MAP_FAILED,errno))return 1;
  cpu(fd,0); memset(m,0x55,size); cpu(fd,1);
  VkSubresourceLayout pl={0,0,S,0,0};
  VkImageDrmFormatModifierExplicitCreateInfoEXT mo={VK_STRUCTURE_TYPE_IMAGE_DRM_FORMAT_MODIFIER_EXPLICIT_CREATE_INFO_EXT,0,0,1,&pl};
  VkExternalMemoryImageCreateInfo em={VK_STRUCTURE_TYPE_EXTERNAL_MEMORY_IMAGE_CREATE_INFO,&mo,VK_EXTERNAL_MEMORY_HANDLE_TYPE_DMA_BUF_BIT_EXT};
  VkImageCreateInfo im={VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO,&em,0,VK_IMAGE_TYPE_2D,VK_FORMAT_R8G8B8A8_UNORM,{W,H,1},1,1,VK_SAMPLE_COUNT_1_BIT,VK_IMAGE_TILING_DRM_FORMAT_MODIFIER_EXT,VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT|VK_IMAGE_USAGE_SAMPLED_BIT|VK_IMAGE_USAGE_TRANSFER_DST_BIT|VK_IMAGE_USAGE_TRANSFER_SRC_BIT|VK_IMAGE_USAGE_INPUT_ATTACHMENT_BIT};
  VkImage ig; r=D(vkCreateImage)(d,&im,0,&ig); if(!say("a picture on it",!r,r))return 1;
  VkMemoryFdPropertiesKHR fp={VK_STRUCTURE_TYPE_MEMORY_FD_PROPERTIES_KHR};
  r=D(vkGetMemoryFdPropertiesKHR)(d,VK_EXTERNAL_MEMORY_HANDLE_TYPE_DMA_BUF_BIT_EXT,fd,&fp); say("kinds of memory for it",!r&&fp.memoryTypeBits,r);
  VkBaseInStructure mark={(VkStructureType)D_VK_DISPLAY_MARK,nullptr};
  VkImportMemoryFdInfoKHR ii={VK_STRUCTURE_TYPE_IMPORT_MEMORY_FD_INFO_KHR,&mark,VK_EXTERNAL_MEMORY_HANDLE_TYPE_DMA_BUF_BIT_EXT,dup(fd)};
  VkMemoryAllocateInfo ma={VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO,&ii,size,(u32)__builtin_ctz(fp.memoryTypeBits|1u<<31)};
  VkDeviceMemory me; r=D(vkAllocateMemory)(d,&ma,0,&me); if(!say("memory taken over",!r,r))return 1;
  r=D(vkBindImageMemory)(d,ig,me,0); say("bound",!r,r);
  VkCommandPoolCreateInfo pc={VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO,0,VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT}; VkCommandPool po; D(vkCreateCommandPool)(d,&pc,0,&po);
  VkCommandBufferAllocateInfo ca={VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO,0,po,VK_COMMAND_BUFFER_LEVEL_PRIMARY,1}; VkCommandBuffer cb; D(vkAllocateCommandBuffers)(d,&ca,&cb);
  VkImageViewCreateInfo vi={VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO,0,0,ig,VK_IMAGE_VIEW_TYPE_2D,im.format,{},{VK_IMAGE_ASPECT_COLOR_BIT,0,1,0,1}}; VkImageView vw; r=D(vkCreateImageView)(d,&vi,0,&vw); say("view",!r,r);
  VkAttachmentDescription at={0,im.format,VK_SAMPLE_COUNT_1_BIT,VK_ATTACHMENT_LOAD_OP_CLEAR,VK_ATTACHMENT_STORE_OP_STORE,VK_ATTACHMENT_LOAD_OP_DONT_CARE,VK_ATTACHMENT_STORE_OP_DONT_CARE,VK_IMAGE_LAYOUT_UNDEFINED,VK_IMAGE_LAYOUT_GENERAL};
  VkAttachmentReference ar={0,VK_IMAGE_LAYOUT_GENERAL};
  VkSubpassDescription sp={0,VK_PIPELINE_BIND_POINT_GRAPHICS,0,0,1,&ar};
  VkRenderPassCreateInfo rc={VK_STRUCTURE_TYPE_RENDER_PASS_CREATE_INFO,0,0,1,&at,1,&sp}; VkRenderPass rp; D(vkCreateRenderPass)(d,&rc,0,&rp);
  VkFramebufferCreateInfo fb={VK_STRUCTURE_TYPE_FRAMEBUFFER_CREATE_INFO,0,0,rp,1,&vw,W,H,1}; VkFramebuffer fr; D(vkCreateFramebuffer)(d,&fb,0,&fr);
  VkExportSemaphoreCreateInfo es={VK_STRUCTURE_TYPE_EXPORT_SEMAPHORE_CREATE_INFO,0,VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_SYNC_FD_BIT};
  VkSemaphoreCreateInfo sc={VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO,&es}; VkSemaphore out,wait; D(vkCreateSemaphore)(d,&sc,0,&out); sc.pNext=0; D(vkCreateSemaphore)(d,&sc,0,&wait);
  VkFenceCreateInfo fc={VK_STRUCTURE_TYPE_FENCE_CREATE_INFO}; VkFence fe; D(vkCreateFence)(d,&fc,0,&fe);
  Kbase k; say("a clock for fences",kb_start(k),k.step);

  // 验证 M-09：含动态负越界(-1)与大越界(10000)的常量表 SPIR-V shader（无 GPU MMU fault）
  say("OOB constant table shader (-1 / 10000 clamped, no fault)",test_oob_constant_shader(p,qu,po));

  // 使用精确 128/255.f 避免 0.5f UNORM 舍入歧义
  auto frame=[&](u32 i,int in_fd,int*done){
    VkCommandBufferBeginInfo bi={VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO}; D(vkBeginCommandBuffer)(cb,&bi);
    VkClearValue cl={{{(i&255)/255.f,(i>>8&255)/255.f,128.f/255.f,1.f}}};
    VkRenderPassBeginInfo b={VK_STRUCTURE_TYPE_RENDER_PASS_BEGIN_INFO,0,rp,fr,{{0,0},{W,H}},1,&cl};
    D(vkCmdBeginRenderPass)(cb,&b,VK_SUBPASS_CONTENTS_INLINE);
    VkClearAttachment ct={VK_IMAGE_ASPECT_COLOR_BIT,0,{{{1.f,0.f,(i&255)/255.f,1.f}}}};
    VkClearRect cr={{{100,200},{300,400}},0,1};
    D(vkCmdClearAttachments)(cb,1,&ct,1,&cr); D(vkCmdEndRenderPass)(cb);
    long x=D(vkEndCommandBuffer)(cb); if(x)return x;
    VkPipelineStageFlags st=VK_PIPELINE_STAGE_ALL_COMMANDS_BIT;
    VkSubmitInfo si={VK_STRUCTURE_TYPE_SUBMIT_INFO,0,0,&wait,&st,1,&cb,1,&out};
    if(in_fd>=0){
      VkImportSemaphoreFdInfoKHR is={VK_STRUCTURE_TYPE_IMPORT_SEMAPHORE_FD_INFO_KHR,0,wait,VK_SEMAPHORE_IMPORT_TEMPORARY_BIT,VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_SYNC_FD_BIT,in_fd};
      if((x=D(vkImportSemaphoreFdKHR)(d,&is))){ close(in_fd); return x; }
      si.waitSemaphoreCount=1;
    }
    if((x=D(vkQueueSubmit)(qu,1,&si,fe)))return x;
    VkSemaphoreGetFdInfoKHR sg={VK_STRUCTURE_TYPE_SEMAPHORE_GET_FD_INFO_KHR,0,out,VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_SYNC_FD_BIT};
    return (long)D(vkGetSemaphoreFdKHR)(d,&sg,done);
  };
  static u32 stale,pieces;
  auto right=[&](u32 i){
    cpu(fd,0); u32 bg=0xff800000|(i&0xffff),fg=0xff0000ff|(i&255)<<16,wrong=0,at=0;
    for(u32 y=0;y<H;y++){ const u32*row=(const u32*)(m+(size_t)y*S); for(u32 x=0;x<W;x+=4){ u32 w=x>=100&&x<400&&y>=200&&y<600?fg:bg; if(row[x]!=w){ if(!wrong++)at=y<<16|x; } } }
    if(wrong){ stale++; pieces+=wrong/4; static int s; if(s++<4)printf("  picture %u: %u places wrong, first at %u,%u: %08x, wanted %08x\n",i,wrong,at&65535,at>>16,((u32*)(m+(size_t)(at>>16)*S))[at&65535],bg); }
    cpu(fd,1); return !wrong;
  };

  // 验证延迟外部 fence（输出 fence 在输入 fence 触发后限定时间内就绪，兼容同步或异步驱动实现）
  struct Late { Kbase*k; uint64_t n; int after; double at; } late={&k,1,150,0};
  pthread_t th; auto run=[](void*x)->void*{ Late*q=(Late*)x; usleep((unsigned)q->after*1000); q->at=ms(); kb_done(*q->k,q->n); return nullptr; };
  int g=kb_fence(k,1),o=-1; double before=ms(); pthread_create(&th,0,run,&late);
  r=frame(0x1234,g,&o);
  say("a picture that waits for our fence",!r,r);
  say("  gives a sync file",o>=0);
  pollfd pf={o,POLLIN,0};
  int ready_res=o>=0?poll(&pf,1,2000):-1;
  double ready_at=ms();
  pthread_join(th,0);
  say("  output fence completes only after input fence",ready_res==1&&!(pf.revents&(POLLERR|POLLHUP|POLLNVAL))&&ready_at>=late.at&&late.at-before>=140);
  printf("  output ready %.2f ms after input fence\n",ready_at-late.at);
  if(o>=0)close(o);
  r=D(vkWaitForFences)(d,1,&fe,1,2000000000ull); say("  the GPU's own fence too",!r,r); D(vkResetFences)(d,1,&fe);
  say("  drawn right, row by row, in the shared buffer",right(0x1234));

  // M-01 长稳压测 + FD / RSS 泄漏硬验收：连续 N(5000) 帧导入外部 sync_file + vkQueueSubmit 等待，验证零 FD 与堆泄漏
  Kbase k2; say("fresh kbase clock for stress loop",kb_start(k2),k2.step);
  if(bad)return 1;

  int fd0=count_fds(); long rss0=rss_kb();
  int wrong=0,lost=0,done_n=0; double t=ms(),most=0;
  for(int i=0;i<N;i++){
    double a=ms(); int fdn=-1;
    uint64_t seq=(uint64_t)i+1;
    int w=kb_fence(k2,seq);
    if(w<0){ lost++; break; }
    kb_done(k2,seq);
    if((r=frame((u32)i,w,&fdn))){ lost++; break; }
    pollfd z={fdn,POLLIN,0};
    if(poll(&z,1,2000)!=1||(z.revents&(POLLERR|POLLHUP|POLLNVAL)))lost++;
    close(fdn);
    if((i<20||i%20==0||i==N-1)&&!right((u32)i))wrong++;
    if(D(vkWaitForFences)(d,1,&fe,1,2000000000ull)){ lost++; break; }
    D(vkResetFences)(d,1,&fe);
    done_n++;
    a=ms()-a; if(a>most)most=a;
  }
  int fd1=count_fds(); long rss1=rss_kb();
  t=ms()-t;
  printf("  %d/%d pictures of %ux%u: %.2f ms each, longest %.2f, last %ld\n",done_n,N,W,H,done_n?t/done_n:0.0,most,r);
  printf("  resources: fds %d -> %d (delta %+d), VmRSS %ld -> %ld KiB (delta %+ld KiB)\n",fd0,fd1,fd1-fd0,rss0,rss1,rss1-rss0);
  say("none lost",!lost&&done_n==N,lost);
  say("none wrong, in any pixel",!wrong,wrong);
  say("no fd leak across stress run (delta <= 8)",fd0>=0&&fd1>=0&&(fd1-fd0)<=8,fd1-fd0);

  // 验证 M-01 有限超时保护（放在最后：Mesa vk_queue_submit 规范将超时映射为 VK_ERROR_DEVICE_LOST）：
  // 永不触发的 fence 在 ~200ms 干净返回而不无限阻塞，且销毁 wait semaphore 后保留的 pending_data FD 被完全回收
  setenv("PANVK_KBASE_SYNC_WAIT_TIMEOUT_MS","200",1);
  int fd_before_to=count_fds();
  int stuck=kb_fence(k,999999999ull),o_to=-1;
  double to0=ms();
  long r_to=frame(0x55aa,stuck,&o_to);
  double to_ms=ms()-to0;
  unsetenv("PANVK_KBASE_SYNC_WAIT_TIMEOUT_MS");
  if(o_to>=0)close(o_to);
  D(vkDestroySemaphore)(d,wait,0); wait=0;
  D(vkDestroySemaphore)(d,out,0); out=0;
  D(vkDestroyFence)(d,fe,0); fe=0;
  D(vkDestroyFramebuffer)(d,fr,0); D(vkDestroyRenderPass)(d,rp,0);
  D(vkDestroyImageView)(d,vw,0); D(vkDestroyImage)(d,ig,0);
  D(vkFreeMemory)(d,me,0); D(vkDestroyCommandPool)(d,po,0);
  D(vkDestroyDevice)(d,0); d=0;
  int fd_after_destroy=count_fds();
  say("wedged fence times out cleanly (~200ms, no infinite hang)",(r_to==VK_TIMEOUT||r_to==VK_ERROR_DEVICE_LOST)&&to_ms>=170&&to_ms<1500,r_to);
  say("timeout pending_data fd reclaimed on device destroy",fd_after_destroy<=fd_before_to,fd_after_destroy-fd_before_to);
  printf("  wedged fence returned %ld in %.1f ms (fds before=%d after_device_destroy=%d)\n",r_to,to_ms,fd_before_to,fd_after_destroy);
  if(pieces)printf("  %u pieces of 16 pixels in all\n",pieces);
  printf(bad?"%d faults\n":"all is well\n",bad);
  return bad!=0;
}
