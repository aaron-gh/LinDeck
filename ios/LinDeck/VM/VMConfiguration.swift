import Foundation
import os

/// QEMU's command line for an installation's VM: the virt machine with TCG (JIT), LinDeck's kernel and
/// initramfs, the installation's disk, the distro scripts (9p), QEMU's user network and the ports of
/// lindeck-agent. ios/tools/vm-host.py runs the same VM on a Mac.
struct VMConfiguration {
    var disk: URL
    /// The downloaded archives and install.list, for an installation's first boot.
    var install: URL?
    var run: RunDirectory
    var cpus: Int
    var memoryMiB: Int
    var initMode: InitMode = .agent
    /// QEMU with TCG's interpreter (no JIT).
    var interpreter = false

    /// The folder of LinDeck in the Files app that Linux has at /sdcard.
    static var sharedFolder: URL {
        let url = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0].appendingPathComponent("Shared")
        try? FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
        return url
    }

    static var defaultCPUs: Int {
        min(4, max(2, ProcessInfo.processInfo.activeProcessorCount - 2))
    }

    /// The memory iOS lets LinDeck use now (os_proc_available_memory), in MiB: about half the phone's
    /// with the increased-memory-limit entitlement, less without it (a free Apple ID's signature).
    static var availableMiB: Int {
        Int(os_proc_available_memory() / (1024 * 1024))
    }

    /// Linux's memory: what iOS allows, less QEMU's code cache and the app's own (about 1 GiB), at most
    /// 4 GiB.
    static var defaultMemoryMiB: Int {
        let budget = availableMiB - codeCacheMiB - 1024
        return min(4096, max(1024, budget / 256 * 256))
    }

    /// QEMU's translated-code cache (tb-size): smaller when iOS allows less memory.
    static var codeCacheMiB: Int {
        availableMiB >= 6144 ? 512 : 256
    }

    var arguments: [String] {
        let guest = Bundle.main.bundleURL.appendingPathComponent("Guest")
        var append = "console=ttyAMA0 root=/dev/vda rw quiet"
        if install != nil { append += " lindeck.install=1" }
        append += " lindeck.init=\(initMode.rawValue)"
        var args = [
            "qemu-system-aarch64", "-nodefaults", "-no-user-config",
            "-L", Bundle.main.bundleURL.appendingPathComponent("qemu").path,
            "-M", "virt", "-cpu", "max,pauth-impdef=on",
            // With JIT, split W^X only: QEMU's iOS path (mach_vm_remap, brk #0x69 for the debugger), whose
            // errors are then reported instead of those of its MAP_JIT fallback.
            "-accel", "tcg,thread=multi,tb-size=\(Self.codeCacheMiB)" + (interpreter ? "" : ",split-wx=on"),
            "-smp", String(cpus), "-m", String(memoryMiB),
            "-kernel", guest.appendingPathComponent("Image").path,
            "-initrd", guest.appendingPathComponent("initramfs").path,
            "-append", append,
            "-drive", "file=\(disk.path),if=none,id=disk,format=raw,cache=writeback,discard=unmap",
            "-device", "virtio-blk-pci,drive=disk",
            "-fsdev", "local,id=distro,path=\(guest.appendingPathComponent("distro").path),security_model=none,readonly=on",
            "-device", "virtio-9p-pci,fsdev=distro,mount_tag=distro",
            "-netdev", "user,id=net", "-device", "virtio-net-pci,netdev=net,romfile=",
            "-device", "virtio-rng-pci", "-device", "virtio-balloon-pci",
            "-device", "virtio-serial-pci",
            "-chardev", "socket,id=control,path=\(run.control.path),server=on,wait=off",
            "-device", "virtserialport,chardev=control,name=lindeck.control",
            "-chardev", "socket,id=audio,path=\(run.audio.path),server=on,wait=off",
            "-device", "virtserialport,chardev=audio,name=lindeck.audio",
            "-chardev", "socket,id=console,path=\(run.console.path),server=on,wait=off",
            "-serial", "chardev:console",
            "-device", "virtio-gpu-pci", "-device", "virtio-keyboard-pci", "-device", "virtio-tablet-pci",
            "-display", "none", "-vnc", "unix:\(run.display.path)",
            // QEMU starts once per process: the guest's power off pauses it, and the app powers the
            // guest on again with the monitor's system_reset and cont.
            "-action", "shutdown=pause",
            "-qmp", "unix:\(run.monitor.path),server=on,wait=off",
        ]
        // LinDeck's folder in the Files app (Documents/Shared) as /sdcard in Linux, as device storage is
        // on Android. Linux owners and modes are kept in extended attributes.
        args += ["-fsdev", "local,id=storage,path=\(Self.sharedFolder.path),security_model=mapped-xattr",
                 "-device", "virtio-9p-pci,fsdev=storage,mount_tag=storage"]
        if let install {
            args += ["-fsdev", "local,id=install,path=\(install.path),security_model=none,readonly=on",
                     "-device", "virtio-9p-pci,fsdev=install,mount_tag=install"]
        }
        return args
    }
}

/// The sockets QEMU makes for the app. Unix socket paths are at most 104 bytes: short names in the
/// app's tmp folder.
struct RunDirectory {
    let url: URL

    init() {
        url = URL(fileURLWithPath: NSTemporaryDirectory()).appendingPathComponent("v")
        try? FileManager.default.removeItem(at: url)
        try? FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
    }

    var control: URL { url.appendingPathComponent("c") }
    var audio: URL { url.appendingPathComponent("a") }
    var console: URL { url.appendingPathComponent("s") }
    var display: URL { url.appendingPathComponent("d") }
    var monitor: URL { url.appendingPathComponent("m") }
}
