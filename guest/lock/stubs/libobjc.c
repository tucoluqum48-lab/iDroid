typedef void *id; typedef void *SEL; typedef void *IMP; typedef void *Method; typedef void *Class;
id objc_getClass(const char*n){return 0;} int objc_getClassList(Class*b,int n){return 0;}
SEL sel_registerName(const char*n){return 0;} const char *sel_getName(SEL s){return 0;}
Method class_getInstanceMethod(Class c,SEL s){return 0;} Class class_getSuperclass(Class c){return 0;}
int class_addMethod(Class c,SEL s,IMP i,const char*t){return 0;}
IMP method_getImplementation(Method m){return 0;} IMP method_setImplementation(Method m,IMP i){return 0;}
const char *method_getTypeEncoding(Method m){return 0;} SEL method_getName(Method m){return 0;}
Method *class_copyMethodList(Class c,unsigned *n){return 0;}
int class_respondsToSelector(Class c,SEL s){return 0;} Class object_getClass(id o){return 0;}
void *objc_msgSend(void){return 0;}
const char *class_getName(Class c){return 0;}
Method class_getClassMethod(Class c,SEL s){return 0;}
void *class_getInstanceVariable(Class c,const char*n){return 0;}
long ivar_getOffset(void *iv){return 0;}
