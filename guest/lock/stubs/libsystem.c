void *__stack_chk_guard; void __stack_chk_fail(void){}
typedef unsigned long size_t; typedef long ssize_t;
int open(const char *p,int f,...){return -1;} int close(int f){return 0;}
ssize_t write(int f,const void*b,size_t n){return 0;} ssize_t read(int f,void*b,size_t n){return 0;}
int mkdir(const char*p,unsigned m){return 0;} int unlink(const char*p){return 0;} int rename(const char*a,const char*b){return 0;}
unsigned sleep(unsigned s){return 0;} int usleep(unsigned u){return 0;} int getpid(void){return 0;}
void *malloc(size_t n){return 0;} void free(void*p){}
void *memcpy(void*d,const void*s,size_t n){return d;}
void *dlsym(void*h,const char*n){return 0;} void *dlopen(const char*p,int f){return 0;}
int pthread_create(unsigned long*t,const void*a,void*(*s)(void*),void*g){return -1;}
int pthread_detach(unsigned long t){return 0;}
void arc4random_buf(void*b,size_t n){}
const char *_Block_signature(void *b){return 0;}
