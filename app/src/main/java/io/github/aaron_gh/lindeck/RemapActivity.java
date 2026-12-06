package io.github.aaron_gh.lindeck;

import android.os.Bundle;
import android.util.SparseIntArray;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.ArrayList;
import java.util.List;

/** Lists key remaps and adds new ones by capturing the source key. */
public class RemapActivity extends AppCompatActivity {
    private SparseIntArray remaps;
    private RecyclerView list;
    private TextView empty;
    private AlertDialog pressDialog;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_remap);
        remaps = Settings.remaps(this).clone();
        list = findViewById(R.id.list);
        empty = findViewById(R.id.empty);
        list.setLayoutManager(new LinearLayoutManager(this));
        list.setAdapter(new Adapter());
        findViewById(R.id.add).setOnClickListener(v -> waitForSource());
        findViewById(R.id.preset_insert).setOnClickListener(v -> put(KeyCodes.RIGHTALT, KeyCodes.INSERT));
        findViewById(R.id.preset_caps).setOnClickListener(v -> put(KeyCodes.RIGHTALT, KeyCodes.CAPSLOCK));
        refresh();
    }

    private void waitForSource() {
        pressDialog = new MaterialAlertDialogBuilder(this)
                .setMessage(R.string.press_source)
                .setNegativeButton(R.string.cancel, null)
                .setOnDismissListener(d -> {
                    KeyForwardService.captureListener = null;
                    pressDialog = null;
                })
                .show();
        // Through the accessibility service, keys Android handles itself (Meta, Alt+Tab) arrive too.
        KeyForwardService.captureListener = (code, held) -> onSourceKey(code);
        pressDialog.setOnKeyListener((d, keyCode, event) -> {
            if (KeyForwardService.isRunning()) return false;
            if (event.getAction() == KeyEvent.ACTION_DOWN && keyCode != KeyEvent.KEYCODE_BACK) {
                int code = KeyCodes.evdev(event);
                if (code != 0) {
                    onSourceKey(code);
                    return true;
                }
            }
            return false;
        });
    }

    private void onSourceKey(int source) {
        if (pressDialog != null) pressDialog.dismiss();
        List<Integer> targets = new ArrayList<>();
        for (int t : KeyCodes.COMMON_TARGETS) targets.add(t);
        for (int t : KeyCodes.allCodes()) if (!targets.contains(t)) targets.add(t);
        String[] names = new String[targets.size()];
        for (int i = 0; i < names.length; i++) names[i] = KeyCodes.name(targets.get(i));
        new MaterialAlertDialogBuilder(this)
                .setTitle(getString(R.string.choose_target, KeyCodes.name(source)))
                .setItems(names, (d, which) -> put(source, targets.get(which)))
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void put(int source, int target) {
        if (source == target) remaps.delete(source);
        else remaps.put(source, target);
        Settings.setRemaps(this, remaps);
        refresh();
    }

    private void refresh() {
        empty.setVisibility(remaps.size() == 0 ? View.VISIBLE : View.GONE);
        list.getAdapter().notifyDataSetChanged();
    }

    @Override
    protected void onDestroy() {
        KeyForwardService.captureListener = null;
        super.onDestroy();
    }

    private final class Adapter extends RecyclerView.Adapter<Holder> {
        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View v = LayoutInflater.from(parent.getContext()).inflate(android.R.layout.simple_list_item_1, parent, false);
            return new Holder(v);
        }

        @Override
        public void onBindViewHolder(@NonNull Holder h, int position) {
            int source = remaps.keyAt(position);
            int target = remaps.valueAt(position);
            h.text.setText(getString(R.string.remap_row, KeyCodes.name(source), KeyCodes.name(target)));
            h.itemView.setOnClickListener(v -> new MaterialAlertDialogBuilder(RemapActivity.this)
                    .setMessage(getString(R.string.remove_remap, KeyCodes.name(source)))
                    .setPositiveButton(R.string.remove, (d, w) -> {
                        remaps.delete(source);
                        Settings.setRemaps(RemapActivity.this, remaps);
                        refresh();
                    })
                    .setNegativeButton(R.string.cancel, null)
                    .show());
        }

        @Override
        public int getItemCount() {
            return remaps.size();
        }
    }

    private static final class Holder extends RecyclerView.ViewHolder {
        final TextView text;

        Holder(View v) {
            super(v);
            text = v.findViewById(android.R.id.text1);
        }
    }
}
