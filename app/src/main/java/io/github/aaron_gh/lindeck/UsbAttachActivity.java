package io.github.aaron_gh.lindeck;

import android.app.Activity;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.os.Bundle;

/**
 * No content: Android starts it with "Open LinDeck" for a connected security key
 * (res/xml/usb_security_keys.xml), which gives LinDeck access to the key. Passes the key to
 * {@link SecurityKeys} and finishes.
 */
public class UsbAttachActivity extends Activity {
    @Override
    @SuppressWarnings("deprecation") // getParcelableExtra(String, Class): Android 13
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        UsbDevice device = getIntent().getParcelableExtra(UsbManager.EXTRA_DEVICE);
        if (device != null) SecurityKeys.opened(device);
        finish();
        overridePendingTransition(0, 0);
    }
}
