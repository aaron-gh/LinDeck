package io.github.aaron_gh.lindeck;

import android.Manifest;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.materialswitch.MaterialSwitch;

import java.util.List;

/** Audio input: on or off, input device, audio source and channels. */
public class AudioInputActivity extends AppCompatActivity {
    private static final int REQUEST_RECORD_AUDIO = 1;

    private LinearLayout root;
    private RadioGroup deviceGroup;
    private MaterialSwitch enabled;
    private AudioManager audioManager;

    private final AudioDeviceCallback deviceCallback = new AudioDeviceCallback() {
        @Override
        public void onAudioDevicesAdded(AudioDeviceInfo[] added) {
            buildDevices();
        }

        @Override
        public void onAudioDevicesRemoved(AudioDeviceInfo[] removed) {
            buildDevices();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle(R.string.audio_input);
        audioManager = getSystemService(AudioManager.class);
        root = Ui.column(this);
        setContentView(Ui.scroll(this, root));
        build();
    }

    @Override
    protected void onStart() {
        super.onStart();
        enabled.setChecked(AudioInput.enabled(this));
        audioManager.registerAudioDeviceCallback(deviceCallback, new Handler(Looper.getMainLooper()));
    }

    @Override
    protected void onStop() {
        audioManager.unregisterAudioDeviceCallback(deviceCallback);
        super.onStop();
    }

    private SharedPreferences prefs() {
        return Settings.prefs(this);
    }

    private void build() {
        enabled = new MaterialSwitch(this);
        enabled.setText(R.string.audio_input);
        enabled.setMinHeight(Ui.dp(this, 48));
        enabled.setChecked(AudioInput.enabled(this));
        enabled.setOnCheckedChangeListener((b, on) -> {
            if (on == AudioInput.enabled(this)) return;
            if (on && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQUEST_RECORD_AUDIO);
                return;
            }
            prefs().edit().putBoolean("audio_input", on).apply();
            applyToSession();
        });
        root.addView(enabled);
        root.addView(Ui.text(this, getString(R.string.audio_input_hint)));

        root.addView(Ui.heading(this, getString(R.string.audio_input_device)));
        deviceGroup = new RadioGroup(this);
        root.addView(deviceGroup);
        buildDevices();

        root.addView(Ui.heading(this, getString(R.string.audio_input_source)));
        RadioGroup sources = new RadioGroup(this);
        String[] names = getResources().getStringArray(R.array.audio_sources);
        boolean unprocessed = AudioInput.unprocessedSupported(this);
        int current = Settings.audioInputSource(this);
        for (int i = 0; i < AudioInput.SOURCES.length; i++) {
            int source = AudioInput.SOURCES[i];
            RadioButton b = radio(names[i]);
            if (source == android.media.MediaRecorder.AudioSource.UNPROCESSED && !unprocessed) {
                b.setText(getString(R.string.audio_source_unsupported, names[i]));
                b.setEnabled(false);
            }
            b.setOnClickListener(v -> {
                prefs().edit().putInt("audio_input_source", source).apply();
                applyToSession();
            });
            sources.addView(b);
            if (source == current) sources.check(b.getId());
        }
        root.addView(sources);

        root.addView(Ui.heading(this, getString(R.string.audio_input_channels)));
        RadioGroup channels = new RadioGroup(this);
        RadioButton mono = radio(getString(R.string.audio_input_mono));
        RadioButton stereo = radio(getString(R.string.audio_input_stereo));
        channels.addView(mono);
        channels.addView(stereo);
        channels.check(Settings.audioInputStereo(this) ? stereo.getId() : mono.getId());
        mono.setOnClickListener(v -> setStereo(false));
        stereo.setOnClickListener(v -> setStereo(true));
        root.addView(channels);
    }

    private void setStereo(boolean on) {
        prefs().edit().putBoolean("audio_input_stereo", on).apply();
        applyToSession();
    }

    private void buildDevices() {
        deviceGroup.removeAllViews();
        String saved = Settings.audioInputDevice(this);
        RadioButton system = radio(getString(R.string.audio_input_system_default));
        system.setOnClickListener(v -> setDevice("", ""));
        deviceGroup.addView(system);
        int checked = saved.isEmpty() ? system.getId() : View.NO_ID;
        List<AudioDeviceInfo> devices = AudioInput.devices(this);
        for (AudioDeviceInfo d : devices) {
            String key = AudioInput.key(d);
            String name = AudioInput.name(d);
            RadioButton b = radio(name);
            b.setOnClickListener(v -> setDevice(key, name));
            deviceGroup.addView(b);
            if (key.equals(saved)) checked = b.getId();
        }
        if (checked == View.NO_ID) {
            // The chosen device is not connected; the system default is used until it is.
            RadioButton b = radio(getString(R.string.audio_input_not_connected, Settings.audioInputDeviceName(this)));
            deviceGroup.addView(b);
            checked = b.getId();
        }
        deviceGroup.check(checked);
    }

    private void setDevice(String key, String name) {
        if (key.equals(Settings.audioInputDevice(this))) return;
        prefs().edit().putString("audio_input_device", key).putString("audio_input_device_name", name).apply();
        applyToSession();
        buildDevices();
    }

    private RadioButton radio(CharSequence text) {
        RadioButton b = new RadioButton(this);
        b.setId(View.generateViewId());
        b.setText(text);
        return b;
    }

    private void applyToSession() {
        if (SessionService.state() == SessionService.State.IDLE) return;
        SessionService.send(this, SessionService.ACTION_AUDIO_INPUT);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQUEST_RECORD_AUDIO) return;
        boolean granted = grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED;
        if (granted) {
            prefs().edit().putBoolean("audio_input", true).apply();
            enabled.setChecked(true);
            applyToSession();
            return;
        }
        enabled.setChecked(false);
        if (shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)) {
            Toast.makeText(this, R.string.audio_input_denied, Toast.LENGTH_LONG).show();
        } else {
            // Denied permanently: Android shows no request; the permission is in App info.
            Toast.makeText(this, R.string.audio_input_denied_settings, Toast.LENGTH_LONG).show();
            startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", getPackageName(), null)));
        }
    }
}
