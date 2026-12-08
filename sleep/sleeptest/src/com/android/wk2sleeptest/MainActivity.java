package com.android.wk2sleeptest;

import android.app.Activity;
import android.graphics.Typeface;
import android.os.Bundle;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.nio.file.Files;
import java.util.List;

/** Starts the test service and shows the end of the log. */
public class MainActivity extends Activity {
    private TextView out;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        out = new TextView(this);
        out.setTypeface(Typeface.MONOSPACE);
        out.setTextSize(11f);
        out.setPadding(16, 16, 16, 16);
        ScrollView s = new ScrollView(this);
        s.addView(out);
        setContentView(s);
        SleepTestService.start(this);
    }

    @Override protected void onResume() {
        super.onResume();
        StringBuilder sb = new StringBuilder();
        try {
            File f = new File(getExternalFilesDir(null), "sleeptest.log");
            List<String> lines = Files.readAllLines(f.toPath());
            for (int i = Math.max(0, lines.size() - 80); i < lines.size(); i++) {
                sb.append(lines.get(i)).append('\n');
            }
        } catch (Throwable t) {
            sb.append("no log yet: ").append(t.getMessage());
        }
        out.setText(sb);
    }
}
