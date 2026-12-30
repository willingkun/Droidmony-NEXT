// The phone's window manager subscribes through libmotion_agent. Android writes quarter turns
// in place; HarmonyOS decides whether the current window should turn.
#include <errno.h>
#include <fcntl.h>
#include <pthread.h>
#include <stdlib.h>
#include <sys/inotify.h>
#include <unistd.h>

#define EXPORT extern "C" __attribute__((visibility("default")))
struct MotionSensorEvent { int type,status,dataLen; int*data; };
using Callback = void(*)(const MotionSensorEvent&);
static const char*path="/dev/msh/rotation";
struct Sensor { int type,fd,wd; Callback cb; pthread_t thread; Sensor*next; };
static Sensor*head;
static pthread_mutex_t lock=PTHREAD_MUTEX_INITIALIZER;
struct Guard { Guard(){ pthread_mutex_lock(&lock); } ~Guard(){ pthread_mutex_unlock(&lock); } };
static Sensor**find(int type,Callback cb){
  Sensor**p=&head;
  while(*p&&((*p)->type!=type||(*p)->cb!=cb))p=&(*p)->next;
  return p;
}

static void*watch(void*arg){
  Sensor*s=(Sensor*)arg; int last=-1;
  for(;;){
    { Guard g; if(*find(s->type,s->cb)!=s)break; }
    int f=open(path,O_RDONLY|O_CLOEXEC);
    if(f>=0){
      char b[2]; ssize_t n=read(f,b,sizeof b); close(f);
      if(n==1&&b[0]>='0'&&b[0]<='3'&&last!=b[0]-'0'){
        last=b[0]-'0'; s->cb({s->type,last,0,nullptr});
      }
    }
    inotify_event event; ssize_t n;
    do n=read(s->fd,&event,sizeof event); while(n<0&&errno==EINTR);
    if(n!=sizeof event||(event.mask&IN_IGNORED))break;
  }
  { Guard g; Sensor**p=find(s->type,s->cb);
    if(*p==s){ *p=s->next; pthread_detach(s->thread); } } // file disappeared before unsubscribe
  close(s->fd); free(s); return nullptr;
}

EXPORT bool MotionSubscribeCallback(int type,Callback cb){
  if(!cb||(type!=700&&type!=701&&type!=703))return false;
  Guard g; if(*find(type,cb))return true;
  Sensor*s=(Sensor*)malloc(sizeof(Sensor)); if(!s)return false;
  *s={type,inotify_init1(IN_CLOEXEC),-1,cb,{},head};
  if(s->fd>=0)s->wd=inotify_add_watch(s->fd,path,IN_CLOSE_WRITE);
  if(s->wd<0||pthread_create(&s->thread,nullptr,watch,s)){ if(s->fd>=0)close(s->fd); free(s); return false; }
  head=s; return true;
}

static bool removeSensor(int type,Callback cb){
  pthread_t thread;
  { Guard g; Sensor**p=cb?find(type,cb):&head;
    Sensor*s=*p; if(!s)return false;
    *p=s->next; thread=s->thread;
    inotify_rm_watch(s->fd,s->wd); } // IN_IGNORED wakes a blocked read
  if(pthread_equal(pthread_self(),thread))pthread_detach(thread);
  else pthread_join(thread,nullptr);
  return true;
}
EXPORT bool MotionUnsubscribeCallback(int type,Callback cb){ return cb&&removeSensor(type,cb); }
__attribute__((destructor)) static void stop(){ while(removeSensor(0,nullptr)){} }
