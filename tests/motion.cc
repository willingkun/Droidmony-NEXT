// Linux: c++ -pthread tests/motion.cc -o /tmp/motion && /tmp/motion
#include <assert.h>
#include "../drivers/display/motion.cc"

static int messages[2];
static void turned(const MotionSensorEvent&e){
  assert(e.dataLen==0&&!e.data);
  int value=e.type*10+e.status; assert(write(messages[1],&value,sizeof value)==sizeof value);
}
static void turn(char status){
  int fd=open(path,O_WRONLY|O_TRUNC); assert(fd>=0&&write(fd,&status,1)==1); close(fd);
}
static int next(){ int value; assert(read(messages[0],&value,sizeof value)==sizeof value); return value; }

int main(){
  alarm(5);
  char name[]="/tmp/msh-turn-XXXXXX"; int fd=mkstemp(name);
  assert(fd>=0&&pipe(messages)==0); close(fd); path=name;
  assert(!MotionSubscribeCallback(700,nullptr)&&!MotionSubscribeCallback(999,turned));
  turn('1'); assert(MotionSubscribeCallback(700,turned)&&next()==7001);
  assert(MotionSubscribeCallback(700,turned)); // still only one notification per turn
  turn('2'); assert(next()==7002); turn('3'); assert(next()==7003); turn('0'); assert(next()==7000);
  turn('0'); turn('9'); turn('1'); assert(next()==7001);
  assert(MotionSubscribeCallback(701,turned)&&next()==7011);
  assert(MotionUnsubscribeCallback(700,turned)&&!MotionUnsubscribeCallback(700,turned));
  turn('2'); assert(next()==7012);
  for(int i=0;i<32;i++){
    assert(MotionSubscribeCallback(703,turned)&&next()==7032);
    assert(MotionUnsubscribeCallback(703,turned));
  }
  stop(); unlink(path); assert(!MotionSubscribeCallback(700,turned));
  close(messages[0]); close(messages[1]);
}
