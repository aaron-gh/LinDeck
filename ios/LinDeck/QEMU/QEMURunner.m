#import "QEMURunner.h"
#import <dlfcn.h>
#import <fcntl.h>
#import <pthread.h>
#import <stdlib.h>
#import <sys/sysctl.h>
#import <unistd.h>

// csops (sys/codesign.h is not in the iOS SDK).
extern int csops(pid_t pid, unsigned int ops, void *useraddr, size_t usersize);
#define CS_OPS_STATUS 0
#define CS_DEBUGGED 0x10000000

// Security framework SPI: the entitlements of this process.
typedef struct __SecTask *SecTaskRef;
extern SecTaskRef SecTaskCreateFromSelf(CFAllocatorRef allocator);
extern CFTypeRef SecTaskCopyValueForEntitlement(SecTaskRef task, CFStringRef entitlement, CFErrorRef *error);

typedef int (*qemu_init_fn)(int, const char *[], const char *[]);
typedef void (*qemu_void_fn)(void);

static qemu_init_fn qemu_init;
static qemu_void_fn qemu_main_loop;
static qemu_void_fn qemu_cleanup;
static void *handle;
static pthread_t qemuThread;
static BOOL isRunning;
static int argc;
static const char **argv;
static const char **envp;
static void (^done)(int);
static int exitStatus;
static NSNumber *loaded;

static void finish(int status) {
    isRunning = NO;
    void (^completion)(int) = done;
    done = nil;
    if (completion) {
        dispatch_async(dispatch_get_global_queue(QOS_CLASS_USER_INITIATED, 0), ^{
            completion(status);
        });
    }
}

/// QEMU's messages (standard output and error) go to Library/Logs/qemu.log, which outlasts the run.
static void redirectOutput(void) {
    NSString *dir = [NSSearchPathForDirectoriesInDomains(NSLibraryDirectory, NSUserDomainMask, YES).firstObject
                     stringByAppendingPathComponent:@"Logs"];
    [NSFileManager.defaultManager createDirectoryAtPath:dir withIntermediateDirectories:YES attributes:nil error:nil];
    NSString *path = [dir stringByAppendingPathComponent:@"qemu.log"];
    int fd = open(path.fileSystemRepresentation, O_WRONLY | O_CREAT | O_TRUNC, 0644);
    if (fd < 0) return;
    dup2(fd, STDOUT_FILENO);
    dup2(fd, STDERR_FILENO);
    close(fd);
    setvbuf(stdout, NULL, _IONBF, 0);
    setvbuf(stderr, NULL, _IONBF, 0);
}

static void *qemuThreadMain(void *unused) {
    fprintf(stderr, "QEMU starting, %d arguments\n", argc);
    for (int i = 0; i < argc; i++) fprintf(stderr, "  %s\n", argv[i]);
    int ret = qemu_init(argc, argv, envp);
    if (ret != 0) {
        finish(ret);
        return NULL;
    }
    qemu_main_loop();
    qemu_cleanup();
    finish(0);
    return NULL;
}

static const char **cStrings(NSArray<NSString *> *strings) {
    const char **list = calloc(strings.count + 1, sizeof(char *));
    for (NSUInteger i = 0; i < strings.count; i++) {
        list[i] = strdup(strings[i].UTF8String);
    }
    return list;
}

@implementation QEMURunner

+ (NSString *)logPath {
    return [[NSSearchPathForDirectoriesInDomains(NSLibraryDirectory, NSUserDomainMask, YES).firstObject
             stringByAppendingPathComponent:@"Logs"] stringByAppendingPathComponent:@"qemu.log"];
}

+ (BOOL)running {
    return isRunning;
}

+ (NSNumber *)loadedInterpreter {
    return loaded;
}

+ (BOOL)hasGetTaskAllow {
    SecTaskRef task = SecTaskCreateFromSelf(NULL);
    if (!task) return NO;
    CFTypeRef value = SecTaskCopyValueForEntitlement(task, CFSTR("get-task-allow"), NULL);
    BOOL allowed = value == kCFBooleanTrue;
    if (value) CFRelease(value);
    CFRelease(task);
    return allowed;
}

+ (BOOL)traced {
    struct kinfo_proc info;
    size_t size = sizeof(info);
    int mib[4] = {CTL_KERN, KERN_PROC, KERN_PROC_PID, getpid()};
    if (sysctl(mib, 4, &info, &size, NULL, 0) != 0) return NO;
    return (info.kp_proc.p_flag & P_TRACED) != 0;
}

+ (BOOL)jitAvailable {
    uint32_t flags = 0;
    return csops(getpid(), CS_OPS_STATUS, &flags, sizeof(flags)) == 0 && (flags & CS_DEBUGGED) != 0;
}

+ (BOOL)startWithArguments:(NSArray<NSString *> *)arguments
               environment:(NSDictionary<NSString *, NSString *> *)environment
               interpreter:(BOOL)interpreter
                     error:(NSError **)error
                completion:(void (^)(int))completion {
    if (isRunning) {
        if (error) *error = [NSError errorWithDomain:@"LinDeck" code:1 userInfo:@{NSLocalizedDescriptionKey: @"The VM is running."}];
        return NO;
    }
    if (loaded && loaded.boolValue != interpreter) {
        if (error) *error = [NSError errorWithDomain:@"LinDeck" code:5 userInfo:@{NSLocalizedDescriptionKey: @"The other QEMU is loaded. Quit LinDeck and open it again."}];
        return NO;
    }
    if (!handle) {
        NSString *folder = NSBundle.mainBundle.privateFrameworksPath;
        if (interpreter) folder = [folder stringByAppendingPathComponent:@"TCI"];
        NSString *path = [folder stringByAppendingPathComponent:@"qemu-aarch64-softmmu.framework/qemu-aarch64-softmmu"];
        handle = dlopen(path.fileSystemRepresentation, RTLD_LOCAL);
        if (!handle) {
            if (error) *error = [NSError errorWithDomain:@"LinDeck" code:2 userInfo:@{NSLocalizedDescriptionKey: [NSString stringWithUTF8String:dlerror()]}];
            return NO;
        }
        qemu_init = (qemu_init_fn)dlsym(handle, "qemu_init");
        qemu_main_loop = (qemu_void_fn)dlsym(handle, "qemu_main_loop");
        qemu_cleanup = (qemu_void_fn)dlsym(handle, "qemu_cleanup");
        if (!qemu_init || !qemu_main_loop || !qemu_cleanup) {
            if (error) *error = [NSError errorWithDomain:@"LinDeck" code:3 userInfo:@{NSLocalizedDescriptionKey: @"QEMU's entry points are missing."}];
            return NO;
        }
        loaded = @(interpreter);
        // QEMU calls exit() when it ends or fails; on QEMU's thread that ends the thread only.
        atexit_b(^{
            if (pthread_equal(pthread_self(), qemuThread)) {
                finish(exitStatus ? exitStatus : 1);
                pthread_exit(NULL);
            }
        });
    }
    NSMutableArray<NSString *> *env = [NSMutableArray array];
    [environment enumerateKeysAndObjectsUsingBlock:^(NSString *key, NSString *value, BOOL *stop) {
        [env addObject:[NSString stringWithFormat:@"%@=%@", key, value]];
    }];
    redirectOutput();
    argc = (int)arguments.count;
    argv = cStrings(arguments);
    envp = cStrings(env);
    done = completion;
    isRunning = YES;
    pthread_attr_t attr;
    pthread_attr_init(&attr);
    pthread_attr_set_qos_class_np(&attr, QOS_CLASS_USER_INTERACTIVE, 0);
    pthread_attr_setstacksize(&attr, 8 * 1024 * 1024);
    if (pthread_create(&qemuThread, &attr, qemuThreadMain, NULL) != 0) {
        isRunning = NO;
        done = nil;
        if (error) *error = [NSError errorWithDomain:@"LinDeck" code:4 userInfo:@{NSLocalizedDescriptionKey: @"QEMU's thread did not start."}];
        return NO;
    }
    return YES;
}

@end
