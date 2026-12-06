package io.github.aaron_gh.lindeck;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.SystemClock;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;
import android.system.StructStat;

import java.io.File;
import java.io.FileDescriptor;
import java.util.ArrayList;
import java.util.List;

/**
 * Android audio input for the PulseAudio source "android_input" (module-pipe-source). Records with
 * AudioRecord and writes 48 kHz stereo s16le to the source's FIFO.
 *
 * <p>module-pipe-source reads the FIFO only while a source output records from it. While no program
 * records, the FIFO holds a short block of silence and AudioRecord is stopped; when PulseAudio reads
 * that block, recording starts. When the FIFO stays full for {@link #IDLE_AFTER_MS}, recording stops.
 */
final class AudioInput {
    static final String SOURCE_NAME = "android_input";
    static final int RATE = 48000;
    private static final int FRAME_BYTES = 4; // s16le, 2 channels in the FIFO
    private static final int CHUNK_FRAMES = RATE / 100; // 10 ms; 1920 bytes, under PIPE_BUF, so writes are atomic
    private static final long IDLE_AFTER_MS = 1000;
    private static final long POLL_MS = 50;
    private static final long RETRY_MS = 2000;

    /** Audio sources offered, in MediaRecorder.AudioSource values, with names in R.array.audio_sources. */
    static final int[] SOURCES = {
            MediaRecorder.AudioSource.MIC,
            MediaRecorder.AudioSource.CAMCORDER,
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            MediaRecorder.AudioSource.VOICE_PERFORMANCE,
            MediaRecorder.AudioSource.UNPROCESSED,
    };

    private final Context context;
    private final File fifo;
    private Thread thread;
    private volatile boolean running;

    AudioInput(Context context, File fifo) {
        this.context = context.getApplicationContext();
        this.fifo = fifo;
    }

    /** The setting is on and RECORD_AUDIO is granted. */
    static boolean enabled(Context c) {
        return Settings.audioInput(c)
                && c.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    /** module-pipe-source arguments for the FIFO. */
    static String moduleArgs(File fifo) {
        return "source_name=" + SOURCE_NAME + " file=\"" + fifo.getAbsolutePath() + "\" format=s16le rate=" + RATE
                + " channels=2 source_properties='device.description=\"Android Audio Input\"'";
    }

    static boolean unprocessedSupported(Context c) {
        return "true".equals(c.getSystemService(AudioManager.class)
                .getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED));
    }

    synchronized void start() {
        if (running) return;
        running = true;
        thread = new Thread(this::run, "audio input");
        thread.start();
    }

    synchronized void stop() {
        running = false;
        Thread t = thread;
        thread = null;
        if (t == null) return;
        t.interrupt();
        try {
            t.join(2000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Applies changed settings: device, audio source, channels. */
    synchronized void restart() {
        stop();
        start();
    }

    private void run() {
        FileDescriptor rfd = null;
        FileDescriptor wfd = null;
        long checked = 0;
        try {
            while (running) {
                if (wfd == null) {
                    try {
                        StructStat st = Os.stat(fifo.getAbsolutePath());
                        if (!OsConstants.S_ISFIFO(st.st_mode)) throw new ErrnoException("stat", OsConstants.ENOENT);
                        // The read end keeps the FIFO open, so the non-blocking write open succeeds,
                        // and lets this thread empty it.
                        rfd = Os.open(fifo.getAbsolutePath(), OsConstants.O_RDONLY | OsConstants.O_NONBLOCK, 0);
                        wfd = Os.open(fifo.getAbsolutePath(), OsConstants.O_WRONLY | OsConstants.O_NONBLOCK, 0);
                        drain(rfd);
                        writeSilence(wfd);
                        checked = SystemClock.elapsedRealtime();
                    } catch (ErrnoException e) {
                        close(rfd);
                        close(wfd);
                        rfd = wfd = null;
                        Thread.sleep(500);
                        continue;
                    }
                }
                if (!hasData(rfd)) {
                    boolean ok = record(wfd);
                    drain(rfd);
                    if (!ok) Thread.sleep(RETRY_MS);
                    writeSilence(wfd);
                    continue;
                }
                Thread.sleep(POLL_MS);
                long now = SystemClock.elapsedRealtime();
                if (now - checked > 1000) {
                    checked = now;
                    // PulseAudio restarted: it made a new FIFO.
                    if (!sameFile(wfd)) {
                        close(rfd);
                        close(wfd);
                        rfd = wfd = null;
                    }
                }
            }
        } catch (InterruptedException ignored) {
        } catch (ErrnoException e) {
            Log.line("Audio input stopped: " + e.getMessage());
        } finally {
            close(rfd);
            close(wfd);
        }
    }

    /** Records until PulseAudio stops reading or the input stops. Returns false if recording failed. */
    private boolean record(FileDescriptor wfd) throws ErrnoException {
        boolean stereo = Settings.audioInputStereo(context);
        int source = Settings.audioInputSource(context);
        int mask = stereo ? AudioFormat.CHANNEL_IN_STEREO : AudioFormat.CHANNEL_IN_MONO;
        int inFrameBytes = stereo ? 4 : 2;
        int min = AudioRecord.getMinBufferSize(RATE, mask, AudioFormat.ENCODING_PCM_16BIT);
        AudioRecord rec;
        try {
            rec = new AudioRecord.Builder()
                    .setContext(context)
                    .setAudioSource(source)
                    .setAudioFormat(new AudioFormat.Builder()
                            .setSampleRate(RATE)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setChannelMask(mask)
                            .build())
                    .setBufferSizeInBytes(Math.max(min, CHUNK_FRAMES * inFrameBytes * 8))
                    .build();
        } catch (RuntimeException e) {
            Log.line("Audio input failed: " + e.getMessage());
            return false;
        }
        if (rec.getState() != AudioRecord.STATE_INITIALIZED) {
            Log.line("Audio input failed: AudioRecord not initialized");
            rec.release();
            return false;
        }
        AudioManager am = context.getSystemService(AudioManager.class);
        AudioDeviceInfo device = find(context, Settings.audioInputDevice(context));
        boolean communication = false;
        if (device != null) {
            rec.setPreferredDevice(device);
            communication = startBluetoothInput(am, device);
        }
        byte[] in = new byte[CHUNK_FRAMES * inFrameBytes];
        byte[] out = stereo ? in : new byte[CHUNK_FRAMES * FRAME_BYTES];
        long fullSince = 0;
        try {
            rec.startRecording();
            if (rec.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                Log.line("Audio input failed: recording did not start");
                return false;
            }
            AudioDeviceInfo routed = rec.getRoutedDevice();
            Log.line("Audio input recording from " + (routed != null ? name(routed) : "system default"));
            while (running) {
                int n = rec.read(in, 0, in.length);
                if (n < 0) {
                    Log.line("Audio input failed: AudioRecord.read returned " + n);
                    return false;
                }
                int frames = n / inFrameBytes;
                if (frames == 0) continue;
                if (!stereo) {
                    for (int i = frames - 1; i >= 0; i--) {
                        byte lo = in[2 * i];
                        byte hi = in[2 * i + 1];
                        out[4 * i] = lo;
                        out[4 * i + 1] = hi;
                        out[4 * i + 2] = lo;
                        out[4 * i + 3] = hi;
                    }
                }
                try {
                    Os.write(wfd, out, 0, frames * FRAME_BYTES);
                    fullSince = 0;
                } catch (ErrnoException e) {
                    if (e.errno != OsConstants.EAGAIN) throw e;
                    long now = SystemClock.elapsedRealtime();
                    if (fullSince == 0) fullSince = now;
                    else if (now - fullSince > IDLE_AFTER_MS) break;
                }
            }
            return true;
        } catch (java.io.InterruptedIOException e) {
            Thread.currentThread().interrupt();
            return true;
        } catch (IllegalStateException e) {
            Log.line("Audio input failed: " + e.getMessage());
            return false;
        } finally {
            try {
                rec.stop();
            } catch (IllegalStateException ignored) {
            }
            rec.release();
            if (communication) am.clearCommunicationDevice();
            Log.line("Audio input idle");
        }
    }

    /** A Bluetooth headset microphone needs the headset as the communication device (SCO or LE audio). */
    private static boolean startBluetoothInput(AudioManager am, AudioDeviceInfo input) {
        int type = input.getType();
        if (type != AudioDeviceInfo.TYPE_BLUETOOTH_SCO && type != AudioDeviceInfo.TYPE_BLE_HEADSET) return false;
        for (AudioDeviceInfo d : am.getAvailableCommunicationDevices()) {
            if (d.getType() == type && d.getAddress().equals(input.getAddress())) {
                return am.setCommunicationDevice(d);
            }
        }
        return false;
    }

    private void writeSilence(FileDescriptor wfd) throws ErrnoException {
        try {
            Os.write(wfd, new byte[CHUNK_FRAMES * FRAME_BYTES], 0, CHUNK_FRAMES * FRAME_BYTES);
        } catch (java.io.InterruptedIOException e) {
            Thread.currentThread().interrupt();
        } catch (ErrnoException e) {
            if (e.errno != OsConstants.EAGAIN) throw e;
        }
    }

    private static void drain(FileDescriptor rfd) {
        byte[] buf = new byte[16384];
        try {
            while (Os.read(rfd, buf, 0, buf.length) > 0) {
                // discard
            }
        } catch (ErrnoException | java.io.InterruptedIOException ignored) {
        }
    }

    private static boolean hasData(FileDescriptor rfd) throws ErrnoException {
        StructPollfd p = new StructPollfd();
        p.fd = rfd;
        p.events = (short) OsConstants.POLLIN;
        return Os.poll(new StructPollfd[]{p}, 0) > 0 && (p.revents & OsConstants.POLLIN) != 0;
    }

    private boolean sameFile(FileDescriptor fd) {
        try {
            StructStat open = Os.fstat(fd);
            StructStat now = Os.stat(fifo.getAbsolutePath());
            return open.st_dev == now.st_dev && open.st_ino == now.st_ino;
        } catch (ErrnoException e) {
            return false;
        }
    }

    private static void close(FileDescriptor fd) {
        if (fd == null) return;
        try {
            Os.close(fd);
        } catch (ErrnoException ignored) {
        }
    }

    // Devices. A device is stored as "type|address"; its ID changes when it reconnects.

    static List<AudioDeviceInfo> devices(Context c) {
        List<AudioDeviceInfo> out = new ArrayList<>();
        for (AudioDeviceInfo d : c.getSystemService(AudioManager.class).getDevices(AudioManager.GET_DEVICES_INPUTS)) {
            switch (d.getType()) {
                case AudioDeviceInfo.TYPE_TELEPHONY:
                case AudioDeviceInfo.TYPE_REMOTE_SUBMIX:
                case AudioDeviceInfo.TYPE_FM_TUNER:
                case AudioDeviceInfo.TYPE_TV_TUNER:
                case AudioDeviceInfo.TYPE_BLUETOOTH_A2DP:
                case AudioDeviceInfo.TYPE_BUS:
                    continue;
                default:
                    out.add(d);
            }
        }
        return out;
    }

    static String key(AudioDeviceInfo d) {
        return d.getType() + "|" + d.getAddress();
    }

    static AudioDeviceInfo find(Context c, String key) {
        if (key == null || key.isEmpty()) return null;
        for (AudioDeviceInfo d : devices(c)) if (key(d).equals(key)) return d;
        return null;
    }

    static String name(AudioDeviceInfo d) {
        String type;
        switch (d.getType()) {
            case AudioDeviceInfo.TYPE_BUILTIN_MIC: type = "Built-in microphone"; break;
            case AudioDeviceInfo.TYPE_WIRED_HEADSET: type = "Wired headset"; break;
            case AudioDeviceInfo.TYPE_USB_DEVICE: type = "USB audio"; break;
            case AudioDeviceInfo.TYPE_USB_HEADSET: type = "USB headset"; break;
            case AudioDeviceInfo.TYPE_USB_ACCESSORY: type = "USB accessory"; break;
            case AudioDeviceInfo.TYPE_BLUETOOTH_SCO: type = "Bluetooth headset (SCO)"; break;
            case AudioDeviceInfo.TYPE_BLE_HEADSET: type = "Bluetooth LE headset"; break;
            case AudioDeviceInfo.TYPE_LINE_ANALOG: type = "Analog line in"; break;
            case AudioDeviceInfo.TYPE_LINE_DIGITAL: type = "Digital line in"; break;
            case AudioDeviceInfo.TYPE_HDMI: type = "HDMI"; break;
            case AudioDeviceInfo.TYPE_DOCK: type = "Dock"; break;
            default: type = "Input type " + d.getType();
        }
        StringBuilder sb = new StringBuilder(type);
        String product = d.getProductName() == null ? "" : d.getProductName().toString();
        if (d.getType() == AudioDeviceInfo.TYPE_BUILTIN_MIC) {
            if (!d.getAddress().isEmpty()) sb.append(" (").append(d.getAddress()).append(')');
        } else if (!product.isEmpty()) {
            sb.append(": ").append(product);
        }
        return sb.toString();
    }
}
