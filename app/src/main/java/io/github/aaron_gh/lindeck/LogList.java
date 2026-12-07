package io.github.aaron_gh.lindeck;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Typeface;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Menu;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.PopupMenu;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.color.MaterialColors;

import java.util.ArrayList;
import java.util.List;

/**
 * The Log tab: one focusable item per log line. Each item has the actions Start Selection, End
 * Selection and Copy. End Selection copies the lines from the selection start to that line,
 * both included, in either direction. Copy copies the one line. Also the Terminal screen's output,
 * whose last line can change.
 */
final class LogList extends RecyclerView.Adapter<LogList.Holder> {
    private static final long NONE = -1;

    private final Context context;
    private final RecyclerView view;
    private final java.util.function.Supplier<Log.Tail> source;
    private final List<String> lines = new ArrayList<>();
    /** Sequence number (Log.Tail) of lines.get(0). */
    private long first;
    /** Sequence number of the selection start, or NONE. */
    private long anchor = NONE;
    /** Sequence number of the line with accessibility focus, or NONE. The list doesn't scroll to new lines while set. */
    private long focused = NONE;

    LogList(RecyclerView view) {
        this(view, Log::tail);
    }

    LogList(RecyclerView view, java.util.function.Supplier<Log.Tail> source) {
        this.view = view;
        this.source = source;
        this.context = view.getContext();
        view.setLayoutManager(new LinearLayoutManager(context));
        view.setItemAnimator(null);
        view.setAdapter(this);
    }

    /** Reads the log again and adds new lines; scrolls to the end if it was there. */
    void refresh() {
        Log.Tail tail = source.get();
        boolean atEnd = !view.canScrollVertically(1);
        long end = first + lines.size();
        long newEnd = tail.first + tail.lines.size();
        if (lines.isEmpty() || tail.first < first || tail.first > end || newEnd < end) {
            lines.clear();
            lines.addAll(tail.lines);
            first = tail.first;
            notifyDataSetChanged();
        } else {
            int removed = (int) (tail.first - first);
            if (removed > 0) {
                lines.subList(0, removed).clear();
                first = tail.first;
                notifyItemRangeRemoved(0, removed);
            }
            // The last line can have changed (the Terminal screen's open line).
            int last = lines.size() - 1;
            int same = (int) (end - 1 - tail.first);
            if (last >= 0 && same >= 0 && same < tail.lines.size() && !lines.get(last).equals(tail.lines.get(same))) {
                lines.set(last, tail.lines.get(same));
                notifyItemChanged(last);
            }
            int added = (int) (newEnd - end);
            if (added > 0) {
                int start = lines.size();
                lines.addAll(tail.lines.subList(tail.lines.size() - added, tail.lines.size()));
                notifyItemRangeInserted(start, added);
            }
        }
        if (atEnd && focused == NONE) scrollToEnd();
    }

    void scrollToEnd() {
        if (!lines.isEmpty()) view.scrollToPosition(lines.size() - 1);
    }

    @Override
    public int getItemCount() {
        return lines.size();
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
        TextView t = new TextView(context);
        t.setLayoutParams(new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        t.setTypeface(Typeface.MONOSPACE);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        int pad = Ui.dp(context, 16);
        t.setPadding(pad, Ui.dp(context, 4), pad, Ui.dp(context, 4));
        t.setFocusable(true);
        TypedValue ripple = new TypedValue();
        context.getTheme().resolveAttribute(android.R.attr.selectableItemBackground, ripple, true);
        t.setForeground(context.getDrawable(ripple.resourceId));
        Holder h = new Holder(t);
        t.setOnLongClickListener(v -> {
            menu(h);
            return true;
        });
        t.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override
            public void onInitializeAccessibilityNodeInfo(@NonNull View host, @NonNull AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.addAction(new AccessibilityNodeInfo.AccessibilityAction(R.id.log_action_start_selection,
                        context.getString(R.string.log_start_selection)));
                info.addAction(new AccessibilityNodeInfo.AccessibilityAction(R.id.log_action_end_selection,
                        context.getString(R.string.log_end_selection)));
                info.addAction(new AccessibilityNodeInfo.AccessibilityAction(R.id.log_action_copy,
                        context.getString(R.string.log_copy)));
            }

            @Override
            public boolean performAccessibilityAction(@NonNull View host, int action, Bundle args) {
                if (action == R.id.log_action_start_selection) return startSelection(h);
                if (action == R.id.log_action_end_selection) return endSelection(h);
                if (action == R.id.log_action_copy) return copy(h);
                if (action == AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS) focused = h.seq;
                else if (action == AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS && focused == h.seq) focused = NONE;
                return super.performAccessibilityAction(host, action, args);
            }
        });
        return h;
    }

    @Override
    public void onBindViewHolder(@NonNull Holder h, int position) {
        h.seq = first + position;
        h.text.setText(lines.get(position));
        boolean start = h.seq == anchor;
        h.text.setStateDescription(start ? context.getString(R.string.log_selection_start_state) : null);
        h.text.setBackgroundColor(start ? MaterialColors.getColor(h.text,
                com.google.android.material.R.attr.colorSecondaryContainer) : 0);
    }

    @Override
    public void onViewRecycled(@NonNull Holder h) {
        if (h.seq == focused) focused = NONE;
    }

    private void menu(Holder h) {
        PopupMenu popup = new PopupMenu(context, h.text);
        Menu m = popup.getMenu();
        m.add(Menu.NONE, R.id.log_action_start_selection, 0, R.string.log_start_selection);
        m.add(Menu.NONE, R.id.log_action_end_selection, 1, R.string.log_end_selection);
        m.add(Menu.NONE, R.id.log_action_copy, 2, R.string.log_copy);
        popup.setOnMenuItemClickListener(item -> {
            int id = item.getItemId();
            if (id == R.id.log_action_start_selection) return startSelection(h);
            if (id == R.id.log_action_end_selection) return endSelection(h);
            return copy(h);
        });
        popup.show();
    }

    private boolean startSelection(Holder h) {
        long old = anchor;
        anchor = h.seq;
        changed(old);
        changed(anchor);
        toast(context.getString(R.string.log_selection_started));
        return true;
    }

    private boolean endSelection(Holder h) {
        if (anchor == NONE) {
            toast(context.getString(R.string.log_no_selection_start));
            return true;
        }
        // Lines before the first kept line are no longer in the log.
        int from = (int) (Math.max(Math.min(anchor, h.seq), first) - first);
        int to = (int) (Math.max(anchor, h.seq) - first);
        long old = anchor;
        anchor = NONE;
        changed(old);
        if (to < 0 || to >= lines.size()) return true;
        clip(String.join("\n", lines.subList(from, to + 1)));
        int n = to - from + 1;
        toast(context.getResources().getQuantityString(R.plurals.log_lines_copied, n, n));
        return true;
    }

    private boolean copy(Holder h) {
        int i = (int) (h.seq - first);
        if (i < 0 || i >= lines.size()) return true;
        clip(lines.get(i));
        toast(context.getString(R.string.log_line_copied));
        return true;
    }

    private void changed(long seq) {
        if (seq >= first && seq < first + lines.size()) notifyItemChanged((int) (seq - first));
    }

    private void clip(String text) {
        context.getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("LinDeck log", text));
    }

    private void toast(String text) {
        Toast.makeText(context, text, Toast.LENGTH_SHORT).show();
    }

    static final class Holder extends RecyclerView.ViewHolder {
        final TextView text;
        long seq;

        Holder(TextView text) {
            super(text);
            this.text = text;
        }
    }
}
