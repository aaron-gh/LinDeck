package io.github.aaron_gh.lindeck;

import android.content.Context;
import android.util.AttributeSet;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The jobs (Jobs): for each, its title and step, and a progress bar while it runs; after it ends,
 * its message, until the next job starts.
 */
public class JobsView extends LinearLayout implements Jobs.Listener {
    private static final int MAX = 1000;

    private final Map<Integer, Row> rows = new HashMap<>();

    public JobsView(Context c) {
        this(c, null);
    }

    public JobsView(Context c, AttributeSet attrs) {
        super(c, attrs);
        setOrientation(VERTICAL);
        setVisibility(GONE);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        Jobs.addListener(this);
        onJobsChanged();
    }

    @Override
    protected void onDetachedFromWindow() {
        Jobs.removeListener(this);
        super.onDetachedFromWindow();
    }

    @Override
    public void onJobsChanged() {
        List<Jobs.Job> jobs = Jobs.all();
        Set<Integer> ids = new HashSet<>();
        for (Jobs.Job j : jobs) ids.add(j.id);
        rows.entrySet().removeIf(e -> {
            if (ids.contains(e.getKey())) return false;
            removeView(e.getValue().view);
            return true;
        });
        for (Jobs.Job j : jobs) {
            Row row = rows.get(j.id);
            if (row == null) {
                row = new Row(getContext());
                rows.put(j.id, row);
                addView(row.view);
            }
            row.show(j);
        }
        setVisibility(jobs.isEmpty() ? GONE : VISIBLE);
    }

    private static final class Row {
        final LinearLayout view;
        final TextView text;
        final ProgressBar bar;

        Row(Context c) {
            view = new LinearLayout(c);
            view.setOrientation(VERTICAL);
            view.setPadding(0, Ui.dp(c, 4), 0, Ui.dp(c, 4));
            text = new TextView(c);
            text.setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyLarge);
            text.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            bar = new ProgressBar(c, null, android.R.attr.progressBarStyleHorizontal);
            bar.setMax(MAX);
            view.addView(text);
            view.addView(bar, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        }

        void show(Jobs.Job j) {
            Context c = text.getContext();
            String s;
            if (j.finished()) {
                s = j.result;
            } else if (j.queued) {
                s = j.title + "\n" + c.getString(R.string.job_waiting);
            } else if (j.step.isEmpty()) {
                s = j.title;
            } else if (j.steps > 0) {
                s = j.title + "\n" + c.getString(R.string.job_step_counted, j.stepIndex, j.steps, j.step);
            } else {
                s = j.title + "\n" + j.step;
            }
            if (!s.contentEquals(text.getText())) text.setText(s);
            if (j.finished() || j.queued) {
                bar.setVisibility(GONE);
                return;
            }
            bar.setVisibility(VISIBLE);
            bar.setContentDescription(j.title);
            double f = j.fraction();
            boolean indeterminate = f < 0;
            if (bar.isIndeterminate() != indeterminate) bar.setIndeterminate(indeterminate);
            if (!indeterminate) bar.setProgress((int) Math.round(f * MAX));
        }
    }
}
