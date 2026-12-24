#import <Foundation/Foundation.h>

NS_ASSUME_NONNULL_BEGIN

/// QEMU (qemu-aarch64-softmmu.framework, UTM's iOS build) in this process, on a thread of its own,
/// as UTM runs it on iOS (UTMProcess.m). QEMU's exit() on that thread ends the thread, not the app.
@interface QEMURunner : NSObject

/// Starts QEMU with argv (argv[0] included): the build with TCG's JIT, or with interpreter, the build
/// with TCG's interpreter (Frameworks/TCI), which needs no JIT. A process loads one of them only: the
/// first start decides. completion runs once, on a background queue, when QEMU ends: status 0 for a
/// normal exit (the guest powered off), otherwise QEMU's error.
+ (BOOL)startWithArguments:(NSArray<NSString *> *)arguments
               environment:(NSDictionary<NSString *, NSString *> *)environment
               interpreter:(BOOL)interpreter
                     error:(NSError **)error
                completion:(void (^)(int status))completion;

/// The build this process loaded: nil before the first start, else @YES for the interpreter.
+ (nullable NSNumber *)loadedInterpreter;

/// QEMU's messages of the last run: Library/Logs/qemu.log.
+ (NSString *)logPath;

/// True when the app is signed with get-task-allow, which a debugger needs to attach.
+ (BOOL)hasGetTaskAllow;

/// True while a debugger is attached (P_TRACED): on TXM devices StikJIT's script is attached and
/// answers QEMU's breakpoint.
+ (BOOL)traced;

/// True while QEMU runs.
+ (BOOL)running;

/// True when the process can map executable pages: a debugger (StikDebug) attached, so CS_DEBUGGED
/// is set. Without it QEMU's TCG cannot run.
+ (BOOL)jitAvailable;

@end

NS_ASSUME_NONNULL_END
