// HPS: the blur that Huawei's GPU has built in, asked for with Vulkan calls of its own (VkImageEffectInfoHUAWEI inside a render pass). HarmonyOS draws its frosted glass only with it.
// Here the driver's front does it with four small shaders: shrink, blur across, blur down, colours. HarmonyOS asks how large the result shall be; a wide blur is small and enlarged by HarmonyOS itself.
#include "shrink.comp.3.h"
#include "shrink.comp.5.h"
#include "across.comp.3.h"
#include "across.comp.5.h"
#include "down.frag.3.h"
#include "down.frag.5.h"
#include "all.vert.h"
#include "sets.h"
// 支持 ≥6 个描述符集的 GPU 使用 set 5 避开 DDGR 自有集合；Adreno 6xx 等仅暴露 set 0..3 时自动切换到 set 3 并在模糊后恢复绑定。
static constexpr u32 hps_high=5,hps_low=3;
static constexpr u32 blur_set(u32 limit){ return limit>hps_high?hps_high:hps_low; }
static u32 set_limit(){
  static u32 limit;
  u32 v=__atomic_load_n(&limit,__ATOMIC_ACQUIRE);
  if(v)return v;
  VkPhysicalDevice pd; u32 count=1; VkResult r=I(vkEnumeratePhysicalDevices)(inst,&count,&pd);
  if((r!=VK_SUCCESS&&r!=VK_INCOMPLETE)||!count)return 0;
  VkPhysicalDeviceProperties props; I(vkGetPhysicalDeviceProperties)(pd,&props);
  v=props.limits.maxBoundDescriptorSets;
  __atomic_store_n(&limit,v,__ATOMIC_RELEASE);
  return v;
}
struct HpsInfo { u32 sType; const void*pNext; VkImageView src; u32 flip; VkRect2D from,to; float m[9]; }; struct HpsGauss { u32 sType; const void*pNext; float sigma; const u32*mask; const float*look; }; struct HpsSize { u32 sType; const void*pNext; float sigma; u32 more; VkRect2D from,to; VkImageView src; };
static_assert(offsetof(HpsInfo,from)==0x1c&&offsetof(HpsInfo,m)==0x3c&&offsetof(HpsSize,from)==0x18&&offsetof(HpsGauss,mask)==0x18);
enum { HPS_GAUSS=0x7fffffd2 };
API VkResult x_vkQueryHpsEffectTypeHUAWEI(VkDevice,u32*n,u32*o){ if(o&&*n)o[0]=HPS_GAUSS; *n=1; return VK_SUCCESS; }
static u32 small(u32 n,float sigma){ u32 s=1; while(sigma/s>=4.5f&&s<32)s*=2; u32 r=(n+s-1)/s,least=n<8?n:8; r=r<least?least:r; return r?r:1; }
API void x_vkGetBlurImageSizeHUAWEI(VkDevice,const HpsSize*i,VkRect2D*o){ o->offset={0,0}; o->extent={small(i->to.extent.width,i->sigma),small(i->to.extent.height,i->sigma)}; }
// ---- what is known of the render passes, and of the pass each command buffer is in ----
// refs 初始为 1（归链表持有），使用者查表时在 passl 锁内加引用；dead 与链表摘除只在 passl 锁内读写
struct Pass { VkRenderPass h,cont; VkDevice d; VkSampleCountFlagBits samples; u32 colors; VkPipeline pipe; int refs; bool dead,clear_risk; Pass*next; }; static Pass*passes[256]; static Lock passl; static u32 pslot(u64 h){ return (h>>4^h>>12)&255; }
static bool rp_has_clear(const VkRenderPassCreateInfo*c){ if(!c)return false; for(u32 i=0;i<c->attachmentCount;i++){ const auto&a=c->pAttachments[i]; if(a.loadOp==VK_ATTACHMENT_LOAD_OP_CLEAR||a.stencilLoadOp==VK_ATTACHMENT_LOAD_OP_CLEAR)return true; } return false; }
static bool rp_has_clear2(const VkRenderPassCreateInfo2*c){ if(!c)return false; for(u32 i=0;i<c->attachmentCount;i++){ const auto&a=c->pAttachments[i]; if(a.loadOp==VK_ATTACHMENT_LOAD_OP_CLEAR||a.stencilLoadOp==VK_ATTACHMENT_LOAD_OP_CLEAR)return true; } return false; }
// 检查颜色附件 storeOp==DONT_CARE：中断 RenderPass 后 GPU 允许丢弃已绘像素导致重放闪黑
static bool rp_color_dont_care(const VkRenderPassCreateInfo*c){ if(!c||!c->subpassCount||!c->pSubpasses)return false; for(u32 i=0;i<c->pSubpasses[0].colorAttachmentCount;i++){ u32 idx=c->pSubpasses[0].pColorAttachments[i].attachment; if(idx<c->attachmentCount&&c->pAttachments[idx].storeOp==VK_ATTACHMENT_STORE_OP_DONT_CARE)return true; } return false; }
static bool rp_color_dont_care2(const VkRenderPassCreateInfo2*c){ if(!c||!c->subpassCount||!c->pSubpasses)return false; for(u32 i=0;i<c->pSubpasses[0].colorAttachmentCount;i++){ u32 idx=c->pSubpasses[0].pColorAttachments[i].attachment; if(idx<c->attachmentCount&&c->pAttachments[idx].storeOp==VK_ATTACHMENT_STORE_OP_DONT_CARE)return true; } return false; }
static bool safe_load_layout(VkImageLayout l){ return l==VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL||l==VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL||l==VK_IMAGE_LAYOUT_GENERAL||l==VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL||l==VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL||l==VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL||l==VK_IMAGE_LAYOUT_DEPTH_STENCIL_READ_ONLY_OPTIMAL; }
static VkRenderPass make_cont_pass(VkDevice d,const VkRenderPassCreateInfo*c){
  if(!c||c->subpassCount!=1||!c->attachmentCount||c->attachmentCount>8)return VK_NULL_HANDLE;
  bool has_clear=false;
  for(u32 i=0;i<c->attachmentCount;i++){
    const auto&a=c->pAttachments[i];
    if(a.loadOp==VK_ATTACHMENT_LOAD_OP_CLEAR||a.stencilLoadOp==VK_ATTACHMENT_LOAD_OP_CLEAR)has_clear=true;
  }
  if(!has_clear)return VK_NULL_HANDLE;
  VkAttachmentDescription at[8];
  for(u32 i=0;i<c->attachmentCount;i++){
    at[i]=c->pAttachments[i];
    if(at[i].loadOp==VK_ATTACHMENT_LOAD_OP_CLEAR)at[i].loadOp=VK_ATTACHMENT_LOAD_OP_LOAD;
    if(at[i].stencilLoadOp==VK_ATTACHMENT_LOAD_OP_CLEAR)at[i].stencilLoadOp=VK_ATTACHMENT_LOAD_OP_LOAD;
    if(at[i].initialLayout==VK_IMAGE_LAYOUT_UNDEFINED){
      if(!safe_load_layout(at[i].finalLayout))return VK_NULL_HANDLE;
      at[i].initialLayout=at[i].finalLayout;
    }
  }
  VkRenderPassCreateInfo k=*c; k.pAttachments=at;
  VkRenderPass cont=VK_NULL_HANDLE;
  auto fn=D_ON(d,vkCreateRenderPass);
  return fn&&fn(d,&k,nullptr,&cont)==VK_SUCCESS?cont:VK_NULL_HANDLE;
}
static VkRenderPass make_cont_pass2(VkDevice d,const VkRenderPassCreateInfo2*c){
  if(!c||c->subpassCount!=1||!c->attachmentCount||c->attachmentCount>8)return VK_NULL_HANDLE;
  bool has_clear=false;
  for(u32 i=0;i<c->attachmentCount;i++){
    const auto&a=c->pAttachments[i];
    if(a.loadOp==VK_ATTACHMENT_LOAD_OP_CLEAR||a.stencilLoadOp==VK_ATTACHMENT_LOAD_OP_CLEAR)has_clear=true;
  }
  if(!has_clear)return VK_NULL_HANDLE;
  VkAttachmentDescription2 at[8];
  for(u32 i=0;i<c->attachmentCount;i++){
    at[i]=c->pAttachments[i];
    if(at[i].loadOp==VK_ATTACHMENT_LOAD_OP_CLEAR)at[i].loadOp=VK_ATTACHMENT_LOAD_OP_LOAD;
    if(at[i].stencilLoadOp==VK_ATTACHMENT_LOAD_OP_CLEAR)at[i].stencilLoadOp=VK_ATTACHMENT_LOAD_OP_LOAD;
    if(at[i].initialLayout==VK_IMAGE_LAYOUT_UNDEFINED){
      if(!safe_load_layout(at[i].finalLayout))return VK_NULL_HANDLE;
      at[i].initialLayout=at[i].finalLayout;
    }
  }
  VkRenderPassCreateInfo2 k=*c; k.pAttachments=at;
  VkRenderPass cont=VK_NULL_HANDLE;
  auto fn=D_ON(d,vkCreateRenderPass2); if(!fn)fn=D_ON(d,vkCreateRenderPass2KHR);
  return fn&&fn(d,&k,nullptr,&cont)==VK_SUCCESS?cont:VK_NULL_HANDLE;
}
static void pass_add(VkDevice d,VkRenderPass h,VkSampleCountFlagBits s,u32 n,VkRenderPass cont=VK_NULL_HANDLE,bool clear_risk=false){ Pass*p=(Pass*)calloc(1,sizeof(Pass)); if(!p){ if(cont)D_ON(d,vkDestroyRenderPass)(d,cont,nullptr); return; } p->h=h; p->cont=cont; p->d=d; p->samples=s; p->colors=n<8?n:8; p->refs=1; p->clear_risk=clear_risk; passl.lock(); p->next=passes[pslot((u64)h)]; passes[pslot((u64)h)]=p; passl.unlock(); }
// 释放一份引用，最后一个引用负责销毁惰性创建的管线、续画 RenderPass 并释放 Pass；调用方不得持有 passl
static void pass_release(Pass*p){ if(p&&__atomic_sub_fetch(&p->refs,1,__ATOMIC_ACQ_REL)==0){ if(p->pipe)if(auto fn=D_ON(p->d,vkDestroyPipeline))fn(p->d,p->pipe,nullptr); if(p->cont)if(auto fn=D_ON(p->d,vkDestroyRenderPass))fn(p->d,p->cont,nullptr); free(p); } }
API VkResult x_vkCreateRenderPass(VkDevice d,const VkRenderPassCreateInfo*c,const VkAllocationCallbacks*a,VkRenderPass*o){ VkResult r=D_ON(d,vkCreateRenderPass)(d,c,a,o); if(!r&&c->pSubpasses[0].colorAttachmentCount&&c->pSubpasses[0].pColorAttachments[0].attachment!=VK_ATTACHMENT_UNUSED){ VkRenderPass cont=make_cont_pass(d,c); pass_add(d,*o,c->pAttachments[c->pSubpasses[0].pColorAttachments[0].attachment].samples,c->pSubpasses[0].colorAttachmentCount,cont,(rp_has_clear(c)&&!cont)||rp_color_dont_care(c)); } return r; }
API VkResult x_vkCreateRenderPass2(VkDevice d,const VkRenderPassCreateInfo2*c,const VkAllocationCallbacks*a,VkRenderPass*o){ VkResult r=D_ON(d,vkCreateRenderPass2)(d,c,a,o); if(!r&&c->pSubpasses[0].colorAttachmentCount&&c->pSubpasses[0].pColorAttachments[0].attachment!=VK_ATTACHMENT_UNUSED){ VkRenderPass cont=make_cont_pass2(d,c); pass_add(d,*o,c->pAttachments[c->pSubpasses[0].pColorAttachments[0].attachment].samples,c->pSubpasses[0].colorAttachmentCount,cont,(rp_has_clear2(c)&&!cont)||rp_color_dont_care2(c)); } return r; }
API void x_vkDestroyRenderPass(VkDevice d,VkRenderPass h,const VkAllocationCallbacks*a){ Pass*q=nullptr; passl.lock(); for(Pass**p=&passes[pslot((u64)h)];*p;p=&(*p)->next)if((*p)->h==h&&!(*p)->dead){ q=*p; *p=q->next; q->next=nullptr; q->dead=true; break; } passl.unlock(); pass_release(q); if(auto fn=D_ON(d,vkDestroyRenderPass))fn(d,h,a); }
// what a command buffer has set, to be put back after the blur. Slots are found by the buffer's address, eight are tried: several threads record at the same time, and a slot taken from another one would lose its blur (the background of a panel then missing for a picture)
struct Cmd { VkCommandBuffer c; VkRenderPassBeginInfo b; VkClearValue clear[8]; VkRenderPassAttachmentBeginInfo at; VkImageView views[8]; VkPipeline pipe; VkViewport vp; VkRect2D sc; bool has_vp,has_sc; int npush; struct { VkPipelineLayout l; VkShaderStageFlags f; u32 o,n; u8 v[64]; } push[24]; Binds<VkPipelineLayout,VkDescriptorSet> sets; }; static Cmd cmds[512];
// 线程局部快速缓存：同一录制线程连续数百条 vkCmd* 均作用于同一 VkCommandBuffer，避免重复原子哈希探测
static __thread VkCommandBuffer tls_cb; static __thread Cmd*tls_cmd;
static Cmd&cmd_of(VkCommandBuffer c){ if(tls_cb==c&&tls_cmd&&__atomic_load_n(&tls_cmd->c,__ATOMIC_ACQUIRE)==c)return *tls_cmd;
 u32 h=(u32)((u64)c>>4^(u64)c>>12); for(u32 i=0;i<8;i++){ Cmd&s=cmds[(h+i)&511]; if(__atomic_load_n(&s.c,__ATOMIC_ACQUIRE)==c){ tls_cb=c; tls_cmd=&s; return s; } }
 auto fresh=[&](Cmd&s)->Cmd&{ memset((char*)&s+sizeof s.c,0,sizeof s-sizeof s.c); tls_cb=c; tls_cmd=&s; return s; }; for(u32 i=0;i<8;i++){ Cmd&s=cmds[(h+i)&511]; VkCommandBuffer none=VK_NULL_HANDLE; if(__atomic_compare_exchange_n(&s.c,&none,c,false,__ATOMIC_ACQ_REL,__ATOMIC_ACQUIRE))return fresh(s); }
 static u32 told; if(told++<5)LOG(5,"blur: no room for a command buffer"); Cmd&s=cmds[h&511]; __atomic_store_n(&s.c,c,__ATOMIC_RELEASE); return fresh(s); }
static void cmd_drop(VkCommandBuffer c){ if(tls_cb==c){ tls_cb=VK_NULL_HANDLE; tls_cmd=nullptr; } u32 h=(u32)((u64)c>>4^(u64)c>>12); for(u32 i=0;i<8;i++){ Cmd&s=cmds[(h+i)&511]; if(__atomic_load_n(&s.c,__ATOMIC_ACQUIRE)==c)__atomic_store_n(&s.c,(VkCommandBuffer)VK_NULL_HANDLE,__ATOMIC_RELEASE); } }
static void cmd_begin(VkCommandBuffer c,const VkRenderPassBeginInfo*b){ Cmd&s=cmd_of(c); s.b=*b; s.b.pNext=nullptr; if(s.b.clearValueCount>8)s.b.clearValueCount=8; if(b->pClearValues)memcpy(s.clear,b->pClearValues,s.b.clearValueCount*sizeof(VkClearValue)); s.b.pClearValues=s.clear; if(auto*a=(const VkRenderPassAttachmentBeginInfo*)find(b->pNext,VK_STRUCTURE_TYPE_RENDER_PASS_ATTACHMENT_BEGIN_INFO))if(a->attachmentCount<=8){ s.at=*a; s.at.pNext=nullptr; memcpy(s.views,a->pAttachments,a->attachmentCount*sizeof(VkImageView)); s.at.pAttachments=s.views; s.b.pNext=&s.at; } }
API VkResult x_vkBeginCommandBuffer(VkCommandBuffer c,const VkCommandBufferBeginInfo*b){ cmd_drop(c); return D(vkBeginCommandBuffer)(c,b); }
API VkResult x_vkEndCommandBuffer(VkCommandBuffer c){ cmd_drop(c); return D(vkEndCommandBuffer)(c); }
API void x_vkCmdBeginRenderPass(VkCommandBuffer c,const VkRenderPassBeginInfo*b,VkSubpassContents s){ cmd_begin(c,b); D(vkCmdBeginRenderPass)(c,b,s); }
API void x_vkCmdBeginRenderPass2(VkCommandBuffer c,const VkRenderPassBeginInfo*b,const VkSubpassBeginInfo*s){ cmd_begin(c,b); D(vkCmdBeginRenderPass2)(c,b,s); }
API void x_vkCmdBindPipeline(VkCommandBuffer c,VkPipelineBindPoint p,VkPipeline o){ if(p==VK_PIPELINE_BIND_POINT_GRAPHICS)cmd_of(c).pipe=o; D(vkCmdBindPipeline)(c,p,o); }
API void x_vkCmdSetViewport(VkCommandBuffer c,u32 f,u32 n,const VkViewport*v){ if(!f&&n){ Cmd&s=cmd_of(c); s.vp=*v; s.has_vp=true; } D(vkCmdSetViewport)(c,f,n,v); }
API void x_vkCmdSetScissor(VkCommandBuffer c,u32 f,u32 n,const VkRect2D*v){ if(!f&&n){ Cmd&s=cmd_of(c); s.sc=*v; s.has_sc=true; } D(vkCmdSetScissor)(c,f,n,v); }
// the small values HarmonyOS' shaders are given, among them the size of the picture: told once per pass, and the blur's own go to the same place. Without putting them back all that is drawn after a blur in the same pass (the colour of a panel) lands beside the picture
API void x_vkCmdPushConstants(VkCommandBuffer c,VkPipelineLayout l,VkShaderStageFlags f,u32 o,u32 n,const void*v){ Cmd&s=cmd_of(c); for(u32 at=0;at<n;at+=64){ u32 k=n-at<64?n-at:64; int i=0; while(i<s.npush&&(s.push[i].o!=o+at||s.push[i].n!=k||s.push[i].f!=f))i++; if(i<s.npush){ for(int j=i;j+1<s.npush;j++)s.push[j]=s.push[j+1]; s.npush--; } else if(s.npush==24){ for(int j=0;j<23;j++)s.push[j]=s.push[j+1]; s.npush--; } auto&p=s.push[s.npush++]; p.l=l; p.f=f; p.o=o+at; p.n=k; memcpy(p.v,(const u8*)v+at,k); }
 D(vkCmdPushConstants)(c,l,f,o,n,v); }
// 统一记录图形描述符集绑定（set 0..4）：模糊管线使用空 placeholder layout，会按 Vulkan 规范作废 set 0..4 的既有绑定。
API void x_vkCmdBindDescriptorSets(VkCommandBuffer c,VkPipelineBindPoint p,VkPipelineLayout l,u32 first,u32 n,const VkDescriptorSet*s,u32 noff,const u32*off){
  if(p==VK_PIPELINE_BIND_POINT_GRAPHICS)cmd_of(c).sets.add(l,first,n,s,noff,off);
  D(vkCmdBindDescriptorSets)(c,p,l,first,n,s,noff,off);
}
// ---- the blur ----
struct Push { float from[4]; int size[2],taps[2]; float sigma[2],look[2],mask[4]; int at[2],flip; };
struct Blur {
  VkDevice d; u32 set_index; bool ok,has_mp; VkPhysicalDeviceMemoryProperties mp;
  VkSampler smp; VkDescriptorSetLayout set,none; VkPipelineLayout lay; VkPipeline shrink,across; VkShaderModule vs,fs;
  struct Pair { VkImage img[2]; VkImageView view[2]; VkDeviceMemory mem[2]; };
  struct Room { int tid; u32 w,h; Pair cur; } room[32];
  Lock l;
}; static Blur blurs[4]; static Lock blurs_init_l;
static void pair_destroy(VkDevice d,Blur::Pair&p){
  auto dv=D_ON(d,vkDestroyImageView);
  auto di=D_ON(d,vkDestroyImage);
  auto df=D_ON(d,vkFreeMemory);
  for(int i=0;i<2;i++){
    if(p.view[i]&&dv)dv(d,p.view[i],nullptr);
    if(p.img[i]&&di)di(d,p.img[i],nullptr);
    if(p.mem[i]&&df)df(d,p.mem[i],nullptr);
    p.view[i]=VK_NULL_HANDLE; p.img[i]=VK_NULL_HANDLE; p.mem[i]=VK_NULL_HANDLE;
  }
}
static VkShaderModule module(VkDevice d,const u32*p,size_t n){ VkShaderModuleCreateInfo c={VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO}; c.codeSize=n; c.pCode=p; VkShaderModule m=VK_NULL_HANDLE; if(auto fn=D_ON(d,vkCreateShaderModule))fn(d,&c,nullptr,&m); return m; }
static VkPipeline compute(VkDevice d,VkPipelineLayout lay,VkShaderModule m){ if(!m)return VK_NULL_HANDLE; VkComputePipelineCreateInfo c={VK_STRUCTURE_TYPE_COMPUTE_PIPELINE_CREATE_INFO}; c.stage={VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO,nullptr,0,VK_SHADER_STAGE_COMPUTE_BIT,m,"main"}; c.layout=lay; VkPipeline p=VK_NULL_HANDLE; if(auto fn=D_ON(d,vkCreateComputePipelines))fn(d,VK_NULL_HANDLE,1,&c,nullptr,&p); if(auto dm=D_ON(d,vkDestroyShaderModule))dm(d,m,nullptr); return p; }
static bool blur_init(Blur&b,VkDevice d){
  u32 lim=set_limit();
  if(!lim)return false;
  b.set_index=blur_set(lim);
  if(b.set_index>=lim)return false;
  VkPhysicalDevice pd; u32 pn=1; if(!I(vkEnumeratePhysicalDevices)(inst,&pn,&pd)&&pn){ I(vkGetPhysicalDeviceMemoryProperties)(pd,&b.mp); b.has_mp=true; }
  VkSamplerCreateInfo s={VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO}; s.magFilter=s.minFilter=VK_FILTER_LINEAR; s.addressModeU=s.addressModeV=s.addressModeW=VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE; if(auto fn=D_ON(d,vkCreateSampler))fn(d,&s,nullptr,&b.smp);
  VkDescriptorSetLayoutBinding bi[2]={{0,VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,1,VK_SHADER_STAGE_COMPUTE_BIT|VK_SHADER_STAGE_FRAGMENT_BIT},{1,VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,1,VK_SHADER_STAGE_COMPUTE_BIT}};
  VkDescriptorSetLayoutCreateInfo l={VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO}; auto dsl=D_ON(d,vkCreateDescriptorSetLayout); if(!dsl)return false; dsl(d,&l,nullptr,&b.none); l.flags=VK_DESCRIPTOR_SET_LAYOUT_CREATE_PUSH_DESCRIPTOR_BIT_KHR; l.bindingCount=2; l.pBindings=bi; dsl(d,&l,nullptr,&b.set);
  VkDescriptorSetLayout sets[hps_high+1]; for(u32 j=0;j<b.set_index;j++)sets[j]=b.none; sets[b.set_index]=b.set;
  VkPushConstantRange pr={VK_SHADER_STAGE_COMPUTE_BIT|VK_SHADER_STAGE_FRAGMENT_BIT,0,sizeof(Push)};
  VkPipelineLayoutCreateInfo pl={VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO,nullptr,0,b.set_index+1,sets,1,&pr};
  auto cpl=D_ON(d,vkCreatePipelineLayout); if(!cpl||cpl(d,&pl,nullptr,&b.lay))return false;
  const bool low=b.set_index==hps_low;
  const u32*sh_sh=low?sh_shrink_3:sh_shrink_5; size_t sz_sh=low?sizeof sh_shrink_3:sizeof sh_shrink_5;
  const u32*sh_ac=low?sh_across_3:sh_across_5; size_t sz_ac=low?sizeof sh_across_3:sizeof sh_across_5;
  const u32*sh_dn=low?sh_down_3:sh_down_5; size_t sz_dn=low?sizeof sh_down_3:sizeof sh_down_5;
  b.shrink=compute(d,b.lay,module(d,sh_sh,sz_sh));
  b.across=compute(d,b.lay,module(d,sh_ac,sz_ac));
  b.vs=module(d,sh_all,sizeof sh_all);
  b.fs=module(d,sh_dn,sz_dn);
  return b.shrink&&b.across&&b.vs&&b.fs;
}
// two pictures to work in, one pair for each thread that records: a thread's work goes to one queue, which does one blur after the other; two threads may use two queues at once.
static bool blur_room(Blur&d,Blur::Room&b,u32 w,u32 h){
 if(w<=b.w&&h<=b.h)return true;
 w=((w>b.w?w:b.w)+63)&~63u; h=((h>b.h?h:b.h)+63)&~63u;
 if(!d.has_mp){ VkPhysicalDevice pd=VK_NULL_HANDLE; u32 n=1; VkResult r=I(vkEnumeratePhysicalDevices)(inst,&n,&pd); if((r!=VK_SUCCESS&&r!=VK_INCOMPLETE)||!n||!pd)return false; I(vkGetPhysicalDeviceMemoryProperties)(pd,&d.mp); d.has_mp=true; }
 const VkPhysicalDeviceMemoryProperties&mp=d.mp; Blur::Pair np={}; u32 cnt=mp.memoryTypeCount<32?mp.memoryTypeCount:32;
 auto ci_fn=D_ON(d.d,vkCreateImage); auto mr_fn=D_ON(d.d,vkGetImageMemoryRequirements); auto am_fn=D_ON(d.d,vkAllocateMemory); auto bm_fn=D_ON(d.d,vkBindImageMemory); auto cv_fn=D_ON(d.d,vkCreateImageView);
 if(!ci_fn||!mr_fn||!am_fn||!bm_fn||!cv_fn)return false;
 for(int i=0;i<2;i++){
  VkImageCreateInfo c={VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO}; c.imageType=VK_IMAGE_TYPE_2D; c.format=VK_FORMAT_R16G16B16A16_SFLOAT; c.extent={w,h,1}; c.mipLevels=c.arrayLayers=1; c.samples=VK_SAMPLE_COUNT_1_BIT; c.usage=VK_IMAGE_USAGE_SAMPLED_BIT|VK_IMAGE_USAGE_STORAGE_BIT;
  if(ci_fn(d.d,&c,nullptr,&np.img[i])){ pair_destroy(d.d,np); return false; }
  VkMemoryRequirements r; mr_fn(d.d,np.img[i],&r);
  // 先找带 DEVICE_LOCAL_BIT 的兼容内存类型，找不到再退到任意 memoryTypeBits 兼容位，仍无则逆序清理已建资源（pair_destroy 逐项判空并清零，不重复释放）
  u32 t=0; while(t<cnt&&!((r.memoryTypeBits&(1u<<t))&&(mp.memoryTypes[t].propertyFlags&VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT)))t++;
  if(t>=cnt){ t=0; while(t<cnt&&!(r.memoryTypeBits&(1u<<t)))t++; }
  if(t>=cnt){ pair_destroy(d.d,np); return false; }
  VkMemoryAllocateInfo a={VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO,nullptr,r.size,t};
  if(am_fn(d.d,&a,nullptr,&np.mem[i])){ pair_destroy(d.d,np); return false; }
  if(bm_fn(d.d,np.img[i],np.mem[i],0)){ pair_destroy(d.d,np); return false; }
  VkImageViewCreateInfo vi={VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO}; vi.image=np.img[i]; vi.viewType=VK_IMAGE_VIEW_TYPE_2D; vi.format=c.format; vi.subresourceRange={VK_IMAGE_ASPECT_COLOR_BIT,0,1,0,1};
  if(cv_fn(d.d,&vi,nullptr,&np.view[i])){ pair_destroy(d.d,np); return false; }
 }
 // 与原版一致：扩容时保留旧缓冲不提前销毁，避免 GPU 在途访问已释放图像引起闪花或崩溃
 b.cur=np; b.w=w; b.h=h; return true;
}
static Blur::Room*blur_mine(Blur&b){ int t=(int)gettid(); for(auto&r:b.room)if(r.tid==t)return &r; for(auto&r:b.room)if(!r.tid){ r.tid=t; return &r; } return &b.room[t&31]; }
// 调用方持有 Pass 引用并持 b.l；passl 保护 p.pipe 惰性创建/读取（锁序 b.l -> passl，单向不反序；D 直调 Mesa 不重入 passl）
static VkPipeline blur_pipe(Blur&b,Pass&p){ passl.lock(); if(p.dead){ passl.unlock(); return VK_NULL_HANDLE; } if(VkPipeline cur=__atomic_load_n(&p.pipe,__ATOMIC_ACQUIRE)){ passl.unlock(); return cur; } VkPipelineShaderStageCreateInfo st[2]={{VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO,nullptr,0,VK_SHADER_STAGE_VERTEX_BIT,b.vs,"main"},{VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO,nullptr,0,VK_SHADER_STAGE_FRAGMENT_BIT,b.fs,"main"}}; VkPipelineVertexInputStateCreateInfo vi={VK_STRUCTURE_TYPE_PIPELINE_VERTEX_INPUT_STATE_CREATE_INFO}; VkPipelineInputAssemblyStateCreateInfo ia={VK_STRUCTURE_TYPE_PIPELINE_INPUT_ASSEMBLY_STATE_CREATE_INFO,nullptr,0,VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST};
 VkPipelineViewportStateCreateInfo vp={VK_STRUCTURE_TYPE_PIPELINE_VIEWPORT_STATE_CREATE_INFO,nullptr,0,1,nullptr,1,nullptr}; VkPipelineRasterizationStateCreateInfo rs={VK_STRUCTURE_TYPE_PIPELINE_RASTERIZATION_STATE_CREATE_INFO}; rs.lineWidth=1; VkPipelineMultisampleStateCreateInfo ms={VK_STRUCTURE_TYPE_PIPELINE_MULTISAMPLE_STATE_CREATE_INFO}; ms.rasterizationSamples=p.samples; VkPipelineDepthStencilStateCreateInfo ds={VK_STRUCTURE_TYPE_PIPELINE_DEPTH_STENCIL_STATE_CREATE_INFO}; VkPipelineColorBlendAttachmentState ba[8]={}; ba[0].colorWriteMask=15; VkPipelineColorBlendStateCreateInfo cb={VK_STRUCTURE_TYPE_PIPELINE_COLOR_BLEND_STATE_CREATE_INFO}; cb.attachmentCount=p.colors; cb.pAttachments=ba;
 VkDynamicState dy[2]={VK_DYNAMIC_STATE_VIEWPORT,VK_DYNAMIC_STATE_SCISSOR}; VkPipelineDynamicStateCreateInfo di={VK_STRUCTURE_TYPE_PIPELINE_DYNAMIC_STATE_CREATE_INFO,nullptr,0,2,dy}; VkGraphicsPipelineCreateInfo c={VK_STRUCTURE_TYPE_GRAPHICS_PIPELINE_CREATE_INFO}; c.stageCount=2; c.pStages=st; c.pVertexInputState=&vi; c.pInputAssemblyState=&ia; c.pViewportState=&vp; c.pRasterizationState=&rs; c.pMultisampleState=&ms; c.pDepthStencilState=&ds; c.pColorBlendState=&cb; c.pDynamicState=&di; c.layout=b.lay; c.renderPass=p.h; VkPipeline np=VK_NULL_HANDLE; if(auto gp=D_ON(b.d,vkCreateGraphicsPipelines))gp(b.d,VK_NULL_HANDLE,1,&c,nullptr,&np); __atomic_store_n(&p.pipe,np,__ATOMIC_RELEASE); passl.unlock(); return np; }
// 修复并发发布竞态：必须在全部管线与着色器初始化完成后，最后才以 release 语义发布 b->d。
static Blur*blur_for(VkDevice d){
  for(auto&x:blurs)if(__atomic_load_n(&x.d,__ATOMIC_ACQUIRE)==d)return &x;
  blurs_init_l.lock();
  Blur*b=nullptr; for(auto&x:blurs)if(x.d==d||!x.d){ b=&x; break; }
  if(b&&!b->d){
    bool ok=blur_init(*b,d);
    b->ok=ok;
    LOG(5,"blur: %{public}s (set %{public}u)",ok?"ready":"no pipelines",b->set_index);
    __atomic_store_n(&b->d,d,__ATOMIC_RELEASE);
  }
  blurs_init_l.unlock();
  return b;
}
// 设备销毁时完整回收归属 d 的 Pass 与 Blur 资源，防止地址复用命中过期管线/图像导致闪黑或 DEVICE_LOST
static void blur_drop(VkDevice d,PFN_vkGetDeviceProcAddr g){
  if(!d||!g)return;
  Pass*dead=nullptr;
  passl.lock();
  for(auto&h:passes)for(Pass**p=&h;*p;){ Pass*q=*p; if(q->d!=d){ p=&q->next; continue; } *p=q->next; q->next=dead; q->dead=true; dead=q; }
  passl.unlock();
  while(dead){ Pass*q=dead; dead=q->next; q->next=nullptr; pass_release(q); }
  Blur snap={}; bool found=false;
  blurs_init_l.lock();
  for(auto&x:blurs){
    if(x.d==d){
      x.l.lock();
      snap.d=x.d; snap.smp=x.smp; snap.set=x.set; snap.none=x.none; snap.lay=x.lay;
      snap.shrink=x.shrink; snap.across=x.across; snap.vs=x.vs; snap.fs=x.fs;
      memcpy(snap.room,x.room,sizeof snap.room);
      x.d=VK_NULL_HANDLE; x.set_index=0; x.ok=false; x.has_mp=false;
      x.smp=VK_NULL_HANDLE; x.set=VK_NULL_HANDLE; x.none=VK_NULL_HANDLE; x.lay=VK_NULL_HANDLE;
      x.shrink=VK_NULL_HANDLE; x.across=VK_NULL_HANDLE; x.vs=VK_NULL_HANDLE; x.fs=VK_NULL_HANDLE;
      memset(x.room,0,sizeof x.room);
      x.l.unlock();
      found=true;
      break;
    }
  }
  blurs_init_l.unlock();
  if(!found)return;
  auto dv=(PFN_vkDestroyImageView)g(d,"vkDestroyImageView");
  auto di=(PFN_vkDestroyImage)g(d,"vkDestroyImage");
  auto df=(PFN_vkFreeMemory)g(d,"vkFreeMemory");
  auto dp=(PFN_vkDestroyPipeline)g(d,"vkDestroyPipeline");
  auto dm=(PFN_vkDestroyShaderModule)g(d,"vkDestroyShaderModule");
  auto ds=(PFN_vkDestroySampler)g(d,"vkDestroySampler");
  auto dl=(PFN_vkDestroyDescriptorSetLayout)g(d,"vkDestroyDescriptorSetLayout");
  auto dpl=(PFN_vkDestroyPipelineLayout)g(d,"vkDestroyPipelineLayout");
  for(auto&r:snap.room)for(int i=0;i<2;i++){
    if(r.cur.view[i]&&dv)dv(d,r.cur.view[i],nullptr);
    if(r.cur.img[i]&&di)di(d,r.cur.img[i],nullptr);
    if(r.cur.mem[i]&&df)df(d,r.cur.mem[i],nullptr);
  }
  if(snap.shrink&&dp)dp(d,snap.shrink,nullptr);
  if(snap.across&&dp)dp(d,snap.across,nullptr);
  if(snap.vs&&dm)dm(d,snap.vs,nullptr);
  if(snap.fs&&dm)dm(d,snap.fs,nullptr);
  if(snap.lay&&dpl)dpl(d,snap.lay,nullptr);
  if(snap.set&&dl)dl(d,snap.set,nullptr);
  if(snap.none&&dl)dl(d,snap.none,nullptr);
  if(snap.smp&&ds)ds(d,snap.smp,nullptr);
}
static void barrier(VkCommandBuffer c,VkPipelineStageFlags from,VkAccessFlags fa,VkPipelineStageFlags to,VkAccessFlags ta,u32 n=0,const VkImageMemoryBarrier*im=nullptr){ VkMemoryBarrier m={VK_STRUCTURE_TYPE_MEMORY_BARRIER,nullptr,fa,ta}; D(vkCmdPipelineBarrier)(c,from,to,0,1,&m,0,nullptr,n,im); }
API void x_vkCmdDrawImageEffectHUAWEI(VkCommandBuffer c,const HpsInfo*i){ auto*g=(const HpsGauss*)find(i->pNext,HPS_GAUSS); Cmd&s=cmd_of(c); if(!g||!s.b.renderPass||!i->src||!i->to.extent.width||!i->to.extent.height)return;
 Pass*p; passl.lock(); for(p=passes[pslot((u64)s.b.renderPass)];p&&(p->h!=s.b.renderPass||p->dead);)p=p->next; if(p)__atomic_add_fetch(&p->refs,1,__ATOMIC_ACQ_REL); passl.unlock(); if(!p){ LOG(6,"blur: unknown pass"); return; }
 // 多 subpass 或无法安全构建 LOAD_OP_LOAD 续画 pass 的 CLEAR RenderPass 禁止中断重放，避免把已绘制画面清黑闪屏
 if(p->clear_risk){ static u32 warned; if(__atomic_add_fetch(&warned,1,__ATOMIC_RELAXED)<=5)LOG(5,"blur: skip interrupting clear pass without continuation"); pass_release(p); return; }
 Blur*b=blur_for(p->d); u32 w=i->to.extent.width,h=i->to.extent.height; VkPipeline last=VK_NULL_HANDLE; VkImage im[2]={}; VkImageView v[2]={}; bool ok=false;
 if(b&&b->ok){
  b->l.lock();
  Blur::Room*rm=blur_mine(*b);
  if(rm&&blur_room(*b,*rm,w,h)&&(last=blur_pipe(*b,*p))){ for(int k=0;k<2;k++)im[k]=rm->cur.img[k],v[k]=rm->cur.view[k]; ok=true; }
  b->l.unlock();
 }
 if(!ok){ LOG(6,"blur: not possible"); pass_release(p); return; }
 // a pass cannot compute: it is ended and begun again. HarmonyOS makes a picture of its own for every blur, nothing is in it yet
 Push u={}; float fw=i->from.extent.width,fh=i->from.extent.height; u.from[0]=i->from.offset.x; u.from[1]=i->from.offset.y; u.from[2]=fw; u.from[3]=fh; u.size[0]=w; u.size[1]=h; u.look[0]=g->look?g->look[0]:1; u.look[1]=g->look?g->look[1]:1; if(g->mask){ u32 m=*g->mask; for(int k=0;k<3;k++)u.mask[k]=(m>>(16-8*k)&255)/255.f; u.mask[3]=(m>>24)/255.f; } u.at[0]=i->to.offset.x; u.at[1]=i->to.offset.y; u.flip=i->flip;
 // 恢复上限 16（常规 8:1 模糊仍为 4，直接命中 shrink.comp 的 4x4 常量展开快路径），避免大半径模糊跳过像素引起滚动闪烁
 auto tap=[](float a,float b){ int n=(int)(a/b/2+.99f); return n<1?1:n>16?16:n; }; u.taps[0]=tap(fw,w); u.taps[1]=tap(fh,h);
 const VkShaderStageFlags both=VK_SHADER_STAGE_COMPUTE_BIT|VK_SHADER_STAGE_FRAGMENT_BIT; auto bind=[&](VkPipelineBindPoint at,VkImageView from,VkImageLayout fl,VkImageView to){ VkDescriptorImageInfo a={b->smp,from,fl},o={VK_NULL_HANDLE,to,VK_IMAGE_LAYOUT_GENERAL}; VkWriteDescriptorSet ws[2]={{VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET,nullptr,VK_NULL_HANDLE,0,0,1,VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,&a},{VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET,nullptr,VK_NULL_HANDLE,1,0,1,VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,&o}}; D(vkCmdPushDescriptorSetKHR)(c,at,b->lay,b->set_index,to?2:1,ws); };
 // 恢复原版全阶段完整内存屏障，消除缩窄屏障引发的跨阶段毛玻璃读写竞态闪屏
 D(vkCmdEndRenderPass)(c); VkImageMemoryBarrier ib[2]; for(int k=0;k<2;k++)ib[k]={VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,nullptr,0,VK_ACCESS_SHADER_WRITE_BIT,VK_IMAGE_LAYOUT_UNDEFINED,VK_IMAGE_LAYOUT_GENERAL,VK_QUEUE_FAMILY_IGNORED,VK_QUEUE_FAMILY_IGNORED,im[k],{VK_IMAGE_ASPECT_COLOR_BIT,0,1,0,1}};
 barrier(c,VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,VK_ACCESS_MEMORY_WRITE_BIT,VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,VK_ACCESS_SHADER_READ_BIT|VK_ACCESS_SHADER_WRITE_BIT,2,ib);
 D(vkCmdBindPipeline)(c,VK_PIPELINE_BIND_POINT_COMPUTE,b->shrink); bind(VK_PIPELINE_BIND_POINT_COMPUTE,i->src,VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,v[0]); D(vkCmdPushConstants)(c,b->lay,both,0,sizeof u,&u); D(vkCmdDispatch)(c,(w+7)/8,(h+7)/8,1); barrier(c,VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,VK_ACCESS_SHADER_WRITE_BIT,VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,VK_ACCESS_SHADER_READ_BIT);
 for(int k=0;k<2;k++){ float x=g->sigma*(k?h/fh:w/fw),y=x*x-.17f; u.sigma[k]=y>.04f?__builtin_sqrtf(y):.2f; int n=(int)(u.sigma[k]*2.5f+1); u.taps[k]=n>20?20:n; }
 D(vkCmdBindPipeline)(c,VK_PIPELINE_BIND_POINT_COMPUTE,b->across); bind(VK_PIPELINE_BIND_POINT_COMPUTE,v[0],VK_IMAGE_LAYOUT_GENERAL,v[1]); D(vkCmdPushConstants)(c,b->lay,both,0,sizeof u,&u); D(vkCmdDispatch)(c,(w+7)/8,(h+7)/8,1); barrier(c,VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,VK_ACCESS_SHADER_WRITE_BIT,VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,VK_ACCESS_MEMORY_READ_BIT|VK_ACCESS_MEMORY_WRITE_BIT);
 // 重放 RenderPass 时若原 pass 含 LOAD_OP_CLEAR，改用 LOAD_OP_LOAD 续画 pass 防止抹掉已绘制的背景/图标并闪黑
 VkRenderPassBeginInfo resume=s.b;
 if(p->cont)resume.renderPass=p->cont;
 D(vkCmdBeginRenderPass)(c,&resume,VK_SUBPASS_CONTENTS_INLINE); D(vkCmdBindPipeline)(c,VK_PIPELINE_BIND_POINT_GRAPHICS,last); VkViewport vp={(float)i->to.offset.x,(float)i->to.offset.y,(float)w,(float)h,0,1}; D(vkCmdSetViewport)(c,0,1,&vp); D(vkCmdSetScissor)(c,0,1,&i->to); bind(VK_PIPELINE_BIND_POINT_GRAPHICS,v[1],VK_IMAGE_LAYOUT_GENERAL,VK_NULL_HANDLE); D(vkCmdPushConstants)(c,b->lay,both,0,sizeof u,&u); D(vkCmdDraw)(c,3,1,0,0);
 if(s.has_vp)D(vkCmdSetViewport)(c,0,1,&s.vp); if(s.has_sc)D(vkCmdSetScissor)(c,0,1,&s.sc); for(int k=0;k<s.npush;k++){ auto&q=s.push[k]; D(vkCmdPushConstants)(c,q.l,q.f,q.o,q.n,q.v); } s.sets.all([&](const auto&q){ D(vkCmdBindDescriptorSets)(c,VK_PIPELINE_BIND_POINT_GRAPHICS,q.l,q.first,q.n,q.s,q.noff,q.off); }); if(s.pipe)D(vkCmdBindPipeline)(c,VK_PIPELINE_BIND_POINT_GRAPHICS,s.pipe); pass_release(p); }
