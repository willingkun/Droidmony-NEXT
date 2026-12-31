// The real Android socket handler, with no Surface attached. It acknowledges
// each frame as it would while the app is in the background.
#include "../native/screen.cc"
extern "C" void*display_host(void*s){
    W=1080; H=2340; HZ=60; DPI=440;
    return serve(s);
}
