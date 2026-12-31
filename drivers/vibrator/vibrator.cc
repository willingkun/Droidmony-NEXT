// Vibrator: replaces the vendor's libhdi_vibrator_impl.z.so, loaded by libvibrator_interface_service_2.0.z.so via HdfLoadVdi.
// Implements OpenHarmony's IVibratorInterfaceVdi (drivers_peripheral/vibrator, Apache 2.0) and forwards haptic requests to Android's Vibrator over MSHDISP (protocol/vib.h).
#include "link.h"
#include "ohos.h"
#include "vib.h"
#define LOG(l,...) HiLogPrint(3,l,0xD001400,"mshvib",__VA_ARGS__)
enum { OK=0, FAIL=-1 };

// libc++ std::string (ABI v1, little-endian 64-bit)
struct Str {
  u8 b[24];
  const char*c()const{
    if(b[0]&1){ const char*p=nullptr; memcpy(&p,b+16,sizeof p); return p?p:""; }
    return (const char*)(b+1);
  }
};
static_assert(sizeof(Str)==24);

// OpenHarmony VDI structs (drivers_peripheral/vibrator/interfaces/v1_1/ivibrator_interface_vdi.h + drivers_interface/vibrator/v2_0/VibratorTypes.idl)
struct DeviceVibratorInfo { int32_t deviceId,vibratorId; };
static_assert(sizeof(DeviceVibratorInfo)==8);

struct HdfVibratorInfoVdi {
  bool isSupportIntensity,isSupportFrequency;
  uint16_t intensityMaxValue,intensityMinValue;
  int16_t frequencyMaxValue,frequencyMinValue;
  int32_t deviceId,vibratorId,position,isLocal;
};
static_assert(sizeof(HdfVibratorInfoVdi)==28);

struct HdfTimeEffectVdi { int32_t delay,time; uint16_t intensity; int16_t frequency; };
struct HdfPrimitiveEffectVdi { int32_t delay,effectId; uint16_t intensity; };
union HdfEffectVdi { HdfTimeEffectVdi timeEffect; HdfPrimitiveEffectVdi primitiveEffect; };
struct HdfCompositeEffectVdi { int32_t type; Vec<HdfEffectVdi> effects; };
struct HdfEffectInfoVdi { int32_t duration; bool isSupportEffect; };
struct CurvePointVdi { int32_t time,intensity,frequency; };
struct HapticEventVdi { int32_t type,time,duration,intensity,frequency,index,pointNum; Vec<CurvePointVdi> points; };
struct HapticPaketVdi { int32_t time,eventNum; Vec<HapticEventVdi> events; };
struct VibratorPackageVdi { int32_t patternNum,packageduration; Vec<HapticPaketVdi> patterns; };
struct HapticCapacityVdi { bool isSupportHdHaptic,isSupportPresetMapping,isSupportTimeDelay; int32_t vibratorId; bool reserved0; int32_t reserved1; };
struct HdfWaveInformation { int32_t vibratorId,waveId; float intensity,frequency; int32_t duration,reserved; };
static_assert(sizeof(HdfCompositeEffectVdi)==32);
static_assert(sizeof(HapticEventVdi)==56);
static_assert(sizeof(HapticPaketVdi)==32);
static_assert(sizeof(VibratorPackageVdi)==32);
static_assert(sizeof(HdfWaveInformation)==24);

// ---- Android bridge over MSHDISP ----
static int vib_fd=-1;
static pthread_mutex_t vib_m=PTHREAD_MUTEX_INITIALIZER;
static u64 end_ns=0;

static int vib_connect(){
  int s=socket(AF_UNIX,SOCK_SEQPACKET|SOCK_CLOEXEC,0);
  if(s<0)return -1;
  sockaddr_un u; memset(&u,0,sizeof u);
  u.sun_family=AF_UNIX; strcpy(u.sun_path,MSHDISP);
  int cr;
  do cr=connect(s,(sockaddr*)&u,offsetof(sockaddr_un,sun_path)+strlen(MSHDISP)+1); while(cr<0&&errno==EINTR);
  if(cr){ close(s); return -1; }
  DMsg m; memset(&m,0,D_HEAD); m.type=D_VIBRATOR;
  ssize_t sr;
  do sr=send(s,&m,D_HEAD,MSG_NOSIGNAL); while(sr<0&&errno==EINTR);
  if(sr!=(ssize_t)D_HEAD){ close(s); return -1; }
  return s;
}

static bool vib_send(const VibMsg&q,u64 total_ms){
  pthread_mutex_lock(&vib_m);
  bool ok=false;
  for(int tries=0;tries<2&&!ok;tries++){
    if(vib_fd<0)vib_fd=vib_connect();
    if(vib_fd<0)break;
    ssize_t r;
    do r=send(vib_fd,&q,sizeof q,MSG_NOSIGNAL); while(r<0&&errno==EINTR);
    if(r==(ssize_t)sizeof q){ ok=true; break; }
    close(vib_fd); vib_fd=-1;
  }
  if(ok)end_ns=total_ms?now()+total_ms*1000000ull:0;
  pthread_mutex_unlock(&vib_m);
  return ok;
}

static u32 clamp_ms(int64_t ms){ return ms<1?1:(ms>60000?60000:(u32)ms); }
static int map_amp(int intensity){ if(intensity<=0)return 0; if(intensity>=100)return 255; int a=(intensity*255+50)/100; return a<1?1:(a>255?255:a); }

static int map_effect(const char*name,int32_t*dur_out){
  int fx=VIB_FX_CLICK,dur=20;
  if(name&&*name){
    if(strstr(name,"double")||strstr(name,"twice")||strstr(name,"ring")){ fx=VIB_FX_DOUBLE; dur=80; }
    else if(strstr(name,"heavy")||strstr(name,"hard")||strstr(name,"strong")||strstr(name,"long")||strstr(name,"alarm")){ fx=VIB_FX_HEAVY; dur=40; }
    else if(strstr(name,"soft")||strstr(name,"light")||strstr(name,"weak")||strstr(name,"scroll")||strstr(name,"slide")){ fx=VIB_FX_SOFT; dur=10; }
    else if(strstr(name,"tick")||strstr(name,"clock")||strstr(name,"key")||strstr(name,"type")){ fx=VIB_FX_TICK; dur=12; }
  }
  if(dur_out)*dur_out=dur;
  return fx;
}

static void wave_push(VibMsg&q,u32 ms,u8 amp,u64&total){
  if(!ms||q.count>=VIB_MAX_STEPS)return;
  if(q.count>0&&q.amplitudes[q.count-1]==amp){
    u32 prev=q.durations[q.count-1];
    u32 next=clamp_ms((int64_t)prev+ms);
    q.durations[q.count-1]=next;
    total+=next-prev;
  } else {
    u32 d=clamp_ms(ms);
    q.durations[q.count]=d;
    q.amplitudes[q.count]=amp;
    q.count++;
    total+=d;
  }
}

static void append_paket(VibMsg&q,const HapticPaketVdi&pkg,u64&total,int64_t&cursor){
  size_t n=pkg.events.size();
  if(pkg.eventNum>=0&&(size_t)pkg.eventNum<n)n=(size_t)pkg.eventNum;
  for(size_t i=0;i<n&&q.count<VIB_MAX_STEPS;i++){
    const HapticEventVdi&e=pkg.events.b[i];
    int64_t start=(int64_t)pkg.time+e.time;
    if(start>cursor){
      if(q.count+1>=VIB_MAX_STEPS)break; // avoid leaving a trailing silence with no room for the pulse
      wave_push(q,clamp_ms(start-cursor),0,total);
    }
    int amp=e.intensity>0?map_amp(e.intensity):180;
    u32 dur=e.type==1?(e.duration>0?clamp_ms(e.duration):15):clamp_ms(e.duration>0?e.duration:30);
    wave_push(q,dur,(u8)amp,total);
    cursor=(start>cursor?start:cursor)+dur;
  }
}

static int32_t play_paket(const HapticPaketVdi&pkg){
  VibMsg q; memset(&q,0,sizeof q); q.op=VIB_WAVE; q.amplitude=-1;
  u64 total=0; int64_t cursor=0;
  append_paket(q,pkg,total,cursor);
  if(!q.count)return OK;
  return vib_send(q,total)?OK:FAIL;
}

// ---- IVibratorInterfaceVdi implementation (vtable order matches OpenHarmony v1_1 + v2_0) ----
struct VibratorVdi {
  virtual ~VibratorVdi(){ pthread_mutex_lock(&vib_m); if(vib_fd>=0){ close(vib_fd); vib_fd=-1; } end_ns=0; pthread_mutex_unlock(&vib_m); }
  virtual int32_t Init(){ LOG(4,"vibrator VDI initialized"); return OK; }
  virtual int32_t StartOnce(uint32_t duration){
    if(!duration)return Stop(0);
    VibMsg q; memset(&q,0,sizeof q); q.op=VIB_ONCE; q.duration=clamp_ms(duration); q.amplitude=-1;
    return vib_send(q,q.duration)?OK:FAIL;
  }
  virtual int32_t Start(const Str&effectType){
    int32_t dur=20;
    VibMsg q; memset(&q,0,sizeof q); q.op=VIB_EFFECT; q.effect=map_effect(effectType.c(),&dur); q.amplitude=-1;
    return vib_send(q,(u64)dur)?OK:FAIL;
  }
  virtual int32_t Stop(int32_t){
    VibMsg q; memset(&q,0,sizeof q); q.op=VIB_STOP;
    return vib_send(q,0)?OK:FAIL;
  }
  virtual int32_t GetVibratorInfo(Vec<HdfVibratorInfoVdi>&info){
    info.resize(1);
    HdfVibratorInfoVdi&v=info.b[0];
    v.isSupportIntensity=true; v.isSupportFrequency=false;
    v.intensityMaxValue=100; v.intensityMinValue=1;
    v.frequencyMaxValue=0; v.frequencyMinValue=0;
    v.deviceId=-1; v.vibratorId=1; v.position=0; v.isLocal=1;
    return OK;
  }
  virtual int32_t GetDeviceVibratorInfo(Vec<HdfVibratorInfoVdi>&info){ return GetVibratorInfo(info); }
  virtual int32_t EnableVibratorModulation(uint32_t duration,uint16_t intensity,int16_t){
    if(!duration||!intensity)return Stop(0);
    VibMsg q; memset(&q,0,sizeof q); q.op=VIB_ONCE; q.duration=clamp_ms(duration); q.amplitude=map_amp(intensity);
    return vib_send(q,q.duration)?OK:FAIL;
  }
  virtual int32_t EnableCompositeEffect(const HdfCompositeEffectVdi&effect){
    VibMsg q; memset(&q,0,sizeof q); q.op=VIB_WAVE; q.amplitude=-1;
    u64 total=0; size_t n=effect.effects.size();
    for(size_t i=0;i<n&&q.count<VIB_MAX_STEPS;i++){
      const HdfEffectVdi&e=effect.effects.b[i];
      if(effect.type==0){
        if(e.timeEffect.delay>0&&e.timeEffect.time>0){
          if(q.count+1>=VIB_MAX_STEPS)break;
          wave_push(q,clamp_ms(e.timeEffect.delay),0,total);
        }
        if(e.timeEffect.time>0){
          int amp=e.timeEffect.intensity>0?map_amp(e.timeEffect.intensity):180;
          wave_push(q,clamp_ms(e.timeEffect.time),(u8)amp,total);
        }
      } else {
        if(e.primitiveEffect.delay>0){
          if(q.count+1>=VIB_MAX_STEPS)break;
          wave_push(q,clamp_ms(e.primitiveEffect.delay),0,total);
        }
        int amp=e.primitiveEffect.intensity>0?map_amp(e.primitiveEffect.intensity):180;
        wave_push(q,20,(u8)amp,total);
      }
    }
    if(!q.count)return OK;
    return vib_send(q,total)?OK:FAIL;
  }
  virtual int32_t GetEffectInfo(const Str&effectType,HdfEffectInfoVdi&info){
    int32_t dur=20; map_effect(effectType.c(),&dur);
    info.duration=dur; info.isSupportEffect=true;
    return OK;
  }
  virtual int32_t IsVibratorRunning(bool&state){
    pthread_mutex_lock(&vib_m); state=end_ns>now(); pthread_mutex_unlock(&vib_m);
    return OK;
  }
  virtual int32_t PlayHapticPattern(const HapticPaketVdi&pkg){ return play_paket(pkg); }
  virtual int32_t GetHapticCapacity(HapticCapacityVdi&cap){
    cap.isSupportHdHaptic=true; cap.isSupportPresetMapping=true; cap.isSupportTimeDelay=true;
    cap.vibratorId=1; cap.reserved0=false; cap.reserved1=0;
    return OK;
  }
  virtual int32_t GetHapticStartUpTime(int32_t,int32_t&startUpTime){ startUpTime=0; return OK; }
  virtual int32_t StartByIntensity(const Str&effectType,uint16_t intensity){
    if(!intensity)return OK;
    int32_t dur=20;
    VibMsg q; memset(&q,0,sizeof q); q.op=VIB_EFFECT; q.effect=map_effect(effectType.c(),&dur); q.amplitude=map_amp(intensity);
    return vib_send(q,(u64)dur)?OK:FAIL;
  }
  virtual int32_t GetAllWaveInfo(int32_t,Vec<HdfWaveInformation>&info){ info.resize(0); return OK; }

  // V2_0 overloads (exact vtable order from ivibrator_interface_vdi.h)
  virtual int32_t StartOnce(const DeviceVibratorInfo&,uint32_t duration){ return StartOnce(duration); }
  virtual int32_t Start(const DeviceVibratorInfo&,const Str&effectType){ return Start(effectType); }
  virtual int32_t Stop(const DeviceVibratorInfo&,int32_t mode){ return Stop(mode); }
  virtual int32_t EnableVibratorModulation(const DeviceVibratorInfo&,uint32_t duration,uint16_t intensity,int16_t frequency){ return EnableVibratorModulation(duration,intensity,frequency); }
  virtual int32_t EnableCompositeEffect(const DeviceVibratorInfo&,const HdfCompositeEffectVdi&effect){ return EnableCompositeEffect(effect); }
  virtual int32_t GetEffectInfo(const DeviceVibratorInfo&,const Str&effectType,HdfEffectInfoVdi&info){ return GetEffectInfo(effectType,info); }
  virtual int32_t IsVibratorRunning(const DeviceVibratorInfo&,bool&state){ return IsVibratorRunning(state); }
  virtual int32_t PlayHapticPattern(const DeviceVibratorInfo&,const HapticPaketVdi&pkg){ return PlayHapticPattern(pkg); }
  virtual int32_t GetHapticCapacity(const DeviceVibratorInfo&,HapticCapacityVdi&cap){ return GetHapticCapacity(cap); }
  virtual int32_t GetHapticStartUpTime(const DeviceVibratorInfo&,int32_t mode,int32_t&startUpTime){ return GetHapticStartUpTime(mode,startUpTime); }
  virtual int32_t StartByIntensity(const DeviceVibratorInfo&,const Str&effectType,uint16_t intensity){ return StartByIntensity(effectType,intensity); }
  virtual int32_t GetAllWaveInfo(const DeviceVibratorInfo&dev,Vec<HdfWaveInformation>&info){ return GetAllWaveInfo(dev.vibratorId,info); }
  virtual int32_t GetDeviceVibratorInfo(const DeviceVibratorInfo&,Vec<HdfVibratorInfoVdi>&info){ return GetVibratorInfo(info); }
  virtual int32_t RegVibratorPlugCallback(const void*&){ return OK; }
  virtual int32_t UnRegVibratorPlugCallback(const void*&){ return OK; }
  virtual int32_t PlayPatternBySessionId(const DeviceVibratorInfo&,uint32_t,const HapticPaketVdi&pkg){ return play_paket(pkg); }
  virtual int32_t PlayPackageBySession(const DeviceVibratorInfo&,uint32_t,const VibratorPackageVdi&pkg){
    VibMsg q; memset(&q,0,sizeof q); q.op=VIB_WAVE; q.amplitude=-1;
    u64 total=0; int64_t cursor=0;
    size_t np=pkg.patterns.size();
    if(pkg.patternNum>=0&&(size_t)pkg.patternNum<np)np=(size_t)pkg.patternNum;
    for(size_t p=0;p<np&&q.count<VIB_MAX_STEPS;p++)append_paket(q,pkg.patterns.b[p],total,cursor);
    if(!q.count)return OK;
    return vib_send(q,total)?OK:FAIL;
  }
  virtual int32_t StopVibrateBySessionId(const DeviceVibratorInfo&,uint32_t){ return Stop(0); }
};

struct HdfVdiBase {
  uint32_t moduleVersion;
  const char*moduleName;
  int (*CreateVdiInstance)(HdfVdiBase*);
  int (*DestoryVdiInstance)(HdfVdiBase*);
};
struct VdiWrapperVibrator {
  HdfVdiBase base;
  VibratorVdi*vibratorModule;
};

static int vdi_create(HdfVdiBase*b){
  if(!b)return FAIL;
  auto*w=(VdiWrapperVibrator*)b;
  if(!w->vibratorModule)w->vibratorModule=new VibratorVdi;
  return w->vibratorModule?OK:FAIL;
}
static int vdi_destroy(HdfVdiBase*b){
  if(!b)return FAIL;
  auto*w=(VdiWrapperVibrator*)b;
  delete w->vibratorModule;
  w->vibratorModule=nullptr;
  return OK;
}

static VdiWrapperVibrator g_vdi={{1,"vibrator_service",vdi_create,vdi_destroy},nullptr};
EXPORT HdfVdiBase*hdfVdiDesc=&g_vdi.base;
