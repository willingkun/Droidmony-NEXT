// Exercise the actual HPS command off screen in a running HarmonyOS container.
#include "vulkan/icd.cc"
extern "C" int HiLogPrint(int,int,unsigned,const char*,const char*,...){ return 0; }
#define CHECK(call) do { VkResult result=(call); if(result){ printf("%s: %d\n",#call,result); return 1; } } while(0)

static_assert(blur_set(4)==3&&blur_set(5)==3&&blur_set(6)==5&&blur_set(8)==5);
static VkPhysicalDeviceMemoryProperties memory;
static uint32_t type_for(VkMemoryRequirements r,VkMemoryPropertyFlags flags){
    for(u32 j=0;j<memory.memoryTypeCount;j++)
        if((r.memoryTypeBits&(1u<<j))&&(memory.memoryTypes[j].propertyFlags&flags)==flags)return j;
    abort();
}
static int test(VkDevice d,VkQueue queue,VkCommandBuffer c,u32 sw,u32 sh,float sigma){
    const u32 w=small(sw,sigma),h=small(sh,sigma);
    // Two colours with a vertical edge. Read back every row after the blur.
    const VkFormat fmt=VK_FORMAT_R8G8B8A8_UNORM;
    const VkImageSubresourceRange range={VK_IMAGE_ASPECT_COLOR_BIT,0,1,0,1};
    VkImage images[2]; VkImageView views[2]; VkDeviceMemory mem[2];
    VkMemoryRequirements req;
    for(int j=0;j<2;j++){
        VkImageCreateInfo ci={VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO};
        ci.imageType=VK_IMAGE_TYPE_2D; ci.extent={j?w:sw,j?h:sh,1}; ci.format=fmt;
        ci.mipLevels=ci.arrayLayers=1; ci.samples=VK_SAMPLE_COUNT_1_BIT;
        ci.usage=j ? VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT|VK_IMAGE_USAGE_TRANSFER_SRC_BIT :
                     VK_IMAGE_USAGE_SAMPLED_BIT|VK_IMAGE_USAGE_TRANSFER_DST_BIT;
        CHECK(D(vkCreateImage)(d,&ci,nullptr,images+j));
        D(vkGetImageMemoryRequirements)(d,images[j],&req);
        VkMemoryAllocateInfo alloc={VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO,nullptr,req.size,type_for(req,0)};
        CHECK(D(vkAllocateMemory)(d,&alloc,nullptr,mem+j));
        CHECK(D(vkBindImageMemory)(d,images[j],mem[j],0));
        VkImageViewCreateInfo vi={VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO};
        vi.image=images[j]; vi.format=fmt; vi.viewType=VK_IMAGE_VIEW_TYPE_2D; vi.subresourceRange=range;
        CHECK(D(vkCreateImageView)(d,&vi,nullptr,views+j));
    }
    VkBuffer buf; VkDeviceMemory storage; u32 *pixels;
    VkBufferCreateInfo bc={VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO};
    bc.size=sw*sh*4; bc.usage=VK_BUFFER_USAGE_TRANSFER_SRC_BIT|VK_BUFFER_USAGE_TRANSFER_DST_BIT;
    CHECK(D(vkCreateBuffer)(d,&bc,nullptr,&buf));
    D(vkGetBufferMemoryRequirements)(d,buf,&req);
    VkMemoryAllocateInfo a={VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO,nullptr,req.size,
        type_for(req,VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT|VK_MEMORY_PROPERTY_HOST_COHERENT_BIT)};
    CHECK(D(vkAllocateMemory)(d,&a,nullptr,&storage));
    CHECK(D(vkBindBufferMemory)(d,buf,storage,0));
    CHECK(D(vkMapMemory)(d,storage,0,VK_WHOLE_SIZE,0,(void**)&pixels));
    for(u32 k=0;k<sw*sh;k++)pixels[k]=(k%sw<sw/2?0xff0000ff:0xffff0000)|(k/sw<sh/2?0:0xff00);
    VkAttachmentDescription att={0,fmt,VK_SAMPLE_COUNT_1_BIT,VK_ATTACHMENT_LOAD_OP_DONT_CARE,
        VK_ATTACHMENT_STORE_OP_STORE,VK_ATTACHMENT_LOAD_OP_DONT_CARE,VK_ATTACHMENT_STORE_OP_DONT_CARE,
        VK_IMAGE_LAYOUT_UNDEFINED,VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL};
    VkAttachmentReference ref={0,VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL};
    VkSubpassDescription sub={}; sub.colorAttachmentCount=1; sub.pColorAttachments=&ref;
    VkRenderPassCreateInfo rp={VK_STRUCTURE_TYPE_RENDER_PASS_CREATE_INFO,nullptr,0,1,&att,1,&sub};
    VkRenderPass pass; CHECK(x_vkCreateRenderPass(d,&rp,nullptr,&pass));
    VkFramebufferCreateInfo fb={VK_STRUCTURE_TYPE_FRAMEBUFFER_CREATE_INFO,nullptr,0,pass,1,views+1,w,h,1};
    VkFramebuffer frame; CHECK(D(vkCreateFramebuffer)(d,&fb,nullptr,&frame));
    VkCommandBufferBeginInfo start={VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO};
    VkSubmitInfo si={VK_STRUCTURE_TYPE_SUBMIT_INFO}; si.commandBufferCount=1; si.pCommandBuffers=&c;
    auto run=[&]()->int{
        CHECK(D(vkQueueSubmit)(queue,1,&si,VK_NULL_HANDLE));
        CHECK(D(vkQueueWaitIdle)(queue));
        return 0;
    };
    CHECK(x_vkBeginCommandBuffer(c,&start));
    VkImageMemoryBarrier ib={VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,nullptr,0,VK_ACCESS_TRANSFER_WRITE_BIT,
        VK_IMAGE_LAYOUT_UNDEFINED,VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,VK_QUEUE_FAMILY_IGNORED,VK_QUEUE_FAMILY_IGNORED,images[0],range};
    D(vkCmdPipelineBarrier)(c,VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,VK_PIPELINE_STAGE_TRANSFER_BIT,0,0,nullptr,0,nullptr,1,&ib);
    VkBufferImageCopy region={0,0,0,{VK_IMAGE_ASPECT_COLOR_BIT,0,0,1},{0,0,0},{sw,sh,1}};
    D(vkCmdCopyBufferToImage)(c,buf,images[0],ib.newLayout,1,&region);
    ib.oldLayout=ib.newLayout; ib.newLayout=VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
    ib.srcAccessMask=VK_ACCESS_TRANSFER_WRITE_BIT; ib.dstAccessMask=VK_ACCESS_SHADER_READ_BIT;
    D(vkCmdPipelineBarrier)(c,VK_PIPELINE_STAGE_TRANSFER_BIT,VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,0,0,nullptr,0,nullptr,1,&ib);
    CHECK(x_vkEndCommandBuffer(c));
    if(run())return 1;
    CHECK(x_vkBeginCommandBuffer(c,&start));
    VkRect2D area={{0,0},{w,h}},source={{0,0},{sw,sh}};
    VkRenderPassBeginInfo begin={VK_STRUCTURE_TYPE_RENDER_PASS_BEGIN_INFO,nullptr,pass,frame,area};
    x_vkCmdBeginRenderPass(c,&begin,VK_SUBPASS_CONTENTS_INLINE);
    HpsGauss gauss={HPS_GAUSS,nullptr,sigma};
    HpsInfo effect={0,&gauss,views[0],0,source,area,{1,0,0,0,1,0,0,0,1}};
    x_vkCmdDrawImageEffectHUAWEI(c,&effect);
    D(vkCmdEndRenderPass)(c);
    CHECK(x_vkEndCommandBuffer(c));
    for(int k=0;k<12;k++)if(run())return 1;
    const int rounds=80;
    u64 startNs=now();
    for(int k=0;k<rounds;k++)if(run())return 1;
    u64 elapsed=now()-startNs;
    CHECK(x_vkBeginCommandBuffer(c,&start));
    region.imageExtent={w,h,1};
    barrier(c,VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,VK_ACCESS_MEMORY_WRITE_BIT,VK_PIPELINE_STAGE_TRANSFER_BIT,VK_ACCESS_TRANSFER_READ_BIT);
    D(vkCmdCopyImageToBuffer)(c,images[1],att.finalLayout,buf,1,&region);
    barrier(c,VK_PIPELINE_STAGE_TRANSFER_BIT,VK_ACCESS_TRANSFER_WRITE_BIT,VK_PIPELINE_STAGE_HOST_BIT,VK_ACCESS_HOST_READ_BIT);
    CHECK(x_vkEndCommandBuffer(c));
    if(run())return 1;
    u32 errors=0;
    for(u32 y=0;y<h;y++){
        u32 *row=pixels+y*w,mid=row[w/2]&255;
        if((row[0]&0xffff00ff)!=0xff0000ff||(row[w-1]&0xffff00ff)!=0xffff0000||mid<80||mid>135)errors++;
        for(u32 x=0;x<w;x++){
            u32 green=row[x]>>8&255;
            if((row[x]>>24)!=255||(x&&(row[x]&255)>(row[x-1]&255))||
               (y&&green<(pixels[(y-1)*w+x]>>8&255))||
               (!y&&green>2)||(y==h-1&&green<253)||(y==h/2&&(green<120||green>165)))errors++;
        }
    }
    printf("%ux%u -> %ux%u: %llu us/submit, middle %08x, %u errors\n",sw,sh,w,h,
        (unsigned long long)(elapsed/rounds/1000),pixels[(h/2)*w+w/2],errors);
    D(vkDestroyFramebuffer)(d,frame,nullptr); x_vkDestroyRenderPass(d,pass,nullptr);
    D(vkUnmapMemory)(d,storage); D(vkDestroyBuffer)(d,buf,nullptr); D(vkFreeMemory)(d,storage,nullptr);
    for(int j=0;j<2;j++){
        D(vkDestroyImageView)(d,views[j],nullptr); D(vkDestroyImage)(d,images[j],nullptr);
        D(vkFreeMemory)(d,mem[j],nullptr);
    }
    return errors!=0;
}
int main(){
    setvbuf(stdout,nullptr,_IONBF,0);
    VkApplicationInfo app={VK_STRUCTURE_TYPE_APPLICATION_INFO}; app.apiVersion=VK_API_VERSION_1_1;
    VkInstanceCreateInfo ic={VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO}; ic.pApplicationInfo=&app;
    VkInstance in; CHECK(x_vkCreateInstance(&ic,nullptr,&in));
    u32 count=1; VkPhysicalDevice pd; CHECK(I(vkEnumeratePhysicalDevices)(in,&count,&pd));
    VkPhysicalDeviceProperties pp; I(vkGetPhysicalDeviceProperties)(pd,&pp);
    printf("%s: maxBoundDescriptorSets=%u\n",pp.deviceName,pp.limits.maxBoundDescriptorSets);
    I(vkGetPhysicalDeviceMemoryProperties)(pd,&memory);
    float priority=1;
    VkDeviceQueueCreateInfo queue={VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO,nullptr,0,0,1,&priority};
    VkDeviceCreateInfo dc={VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO}; dc.queueCreateInfoCount=1; dc.pQueueCreateInfos=&queue;
    VkDevice d; CHECK(x_vkCreateDevice(pd,&dc,nullptr,&d));
    VkQueue q; D(vkGetDeviceQueue)(d,0,0,&q);
    VkCommandPoolCreateInfo pc={VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO,nullptr,VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT,0};
    VkCommandPool pool; CHECK(D(vkCreateCommandPool)(d,&pc,nullptr,&pool));
    VkCommandBufferAllocateInfo ca={VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO,nullptr,pool,VK_COMMAND_BUFFER_LEVEL_PRIMARY,1};
    VkCommandBuffer c; CHECK(D(vkAllocateCommandBuffers)(d,&ca,&c));
    if(blur_set(pp.limits.maxBoundDescriptorSets)>=pp.limits.maxBoundDescriptorSets){ puts("HPS layout exceeds device limit"); return 1; }
    return test(d,q,c,1080,2340,40)||test(d,q,c,1080,640,20)||
           test(d,q,c,135,293,3)||test(d,q,c,63,17,3);
}
