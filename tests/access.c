// Inside HarmonyOS on the phone: looking for a file without following links. HarmonyOS' installer asks this way before it deletes the files of an app.
#include <errno.h>
#include <fcntl.h>
#include <stdio.h>
#include <stdlib.h>
#include <sys/stat.h>
#include <unistd.h>
static int bad; static void is(const char*what,int d,const char*p,int m,int f,int we){ errno=0; int r=faccessat(d,p,m,f),e=r?errno:0; printf("%s: errno %d %s\n",what,e,e==we?"right":"WRONG"); bad+=e!=we; }
int main(){ char t[]="/data/local/tmp/accessXXXXXX"; if(!mkdtemp(t)){ perror("mkdtemp"); return 2; } int d=open(t,O_RDONLY|O_DIRECTORY); close(openat(d,"f",O_CREAT|O_WRONLY,0600)); symlinkat("nowhere",d,"l"); mkdirat(d,"d",0700);
  char p[80]; snprintf(p,sizeof p,"%s/f",t);
  is("a file, whole path",AT_FDCWD,p,F_OK,AT_SYMLINK_NOFOLLOW,0); is("a file",d,"f",F_OK,AT_SYMLINK_NOFOLLOW,0); is("a folder",d,"d",F_OK,AT_SYMLINK_NOFOLLOW,0); is("a link to nothing",d,"l",F_OK,AT_SYMLINK_NOFOLLOW,0);
  is("the link followed",d,"l",F_OK,0,ENOENT); is("nothing there",d,"n",F_OK,AT_SYMLINK_NOFOLLOW,ENOENT); is("may read",d,"f",R_OK|W_OK,AT_SYMLINK_NOFOLLOW,0); is("may not run",d,"f",X_OK,AT_SYMLINK_NOFOLLOW,EACCES); is("an unknown flag",d,"f",F_OK,0x8000,EINVAL);
  unlinkat(d,"f",0); unlinkat(d,"l",0); unlinkat(d,"d",AT_REMOVEDIR); close(d); rmdir(t); printf(bad?"%d WRONG\n":"all right\n",bad); return bad!=0; }
