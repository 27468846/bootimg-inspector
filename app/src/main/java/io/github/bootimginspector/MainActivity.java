package io.github.bootimginspector;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {

    private static final int REQ_PICK = 41;

    private final ExecutorService pool = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());

    private TextView pick;
    private TextView copy;
    private TextView share;
    private TextView status;
    private TextView empty;
    private ProgressBar progress;
    private ScrollView scroll;
    private LinearLayout content;
    private View actions;

    private String reportText = "";
    private String reportTitle = "";

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        pick = findViewById(R.id.pick);
        copy = findViewById(R.id.copy);
        share = findViewById(R.id.share);
        status = findViewById(R.id.status);
        empty = findViewById(R.id.empty);
        progress = findViewById(R.id.progress);
        scroll = findViewById(R.id.scroll);
        content = findViewById(R.id.content);
        actions = findViewById(R.id.actions);

        pick.setOnClickListener(v -> chooseFile());
        copy.setOnClickListener(v -> {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("bootimg", reportText));
            Toast.makeText(this, "已复制到剪贴板", Toast.LENGTH_SHORT).show();
        });
        share.setOnClickListener(v -> {
            Intent i = new Intent(Intent.ACTION_SEND);
            i.setType("text/plain");
            i.putExtra(Intent.EXTRA_SUBJECT, reportTitle);
            i.putExtra(Intent.EXTRA_TEXT, reportText);
            startActivity(Intent.createChooser(i, "分享解析结果"));
        });

        Intent intent = getIntent();
        if (intent != null && intent.getData() != null) {
            handleUri(intent.getData());
        }
    }

    private void chooseFile() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivityForResult(i, REQ_PICK);
        } catch (Exception e) {
            Toast.makeText(this, "未找到文件选择器", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK && resultCode == RESULT_OK && data != null && data.getData() != null) {
            Uri uri = data.getData();
            try {
                getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Throwable ignored) {
            }
            handleUri(uri);
        }
    }

    private void handleUri(Uri uri) {
        String name = new UriSource(this, uri).name();
        reportTitle = name;
        empty.setVisibility(View.GONE);
        status.setVisibility(View.VISIBLE);
        status.setText("准备解析…");
        progress.setVisibility(View.VISIBLE);
        actions.setVisibility(View.GONE);
        clearCards();

        pool.execute(() -> {
            try {
                BootParser.Report rep = BootParser.parse(new UriSource(this, uri), msg -> ui.post(() -> status.setText(msg)));
                String text = "# " + name + "\n\n" + rep.plainText();
                ui.post(() -> render(rep, name, text));
            } catch (Throwable t) {
                ui.post(() -> {
                    progress.setVisibility(View.GONE);
                    status.setVisibility(View.GONE);
                    actions.setVisibility(View.GONE);
                    clearCards();
                    empty.setVisibility(View.VISIBLE);
                    empty.setText("解析失败\n" + t.getClass().getSimpleName() + (t.getMessage() == null ? "" : ": " + t.getMessage()));
                });
            }
        });
    }

    private void clearCards() {
        while (content.getChildCount() > 1) content.removeViewAt(1);
    }

    private void render(BootParser.Report rep, String name, String text) {
        progress.setVisibility(View.GONE);
        status.setVisibility(View.GONE);
        clearCards();
        reportText = text;

        List<BootParser.Section> sections = rep.sections;
        for (BootParser.Section s : sections) {
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setBackgroundResource(R.drawable.bg_card);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(10);
            card.setLayoutParams(lp);
            card.setPadding(dp(16), dp(14), dp(16), dp(14));

            TextView title = new TextView(this);
            title.setText(s.title);
            title.setTextSize(12);
            title.setTextColor(0xFF4D9CFF);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            title.setLetterSpacing(0.04f);
            title.setPadding(0, 0, 0, dp(8));
            card.addView(title);

            for (BootParser.Row r : s.rows) {
                TextView k = new TextView(this);
                k.setText(r.key);
                k.setTextSize(11);
                k.setTextColor(0xFF7C8899);
                k.setPadding(0, dp(6), 0, dp(2));
                card.addView(k);

                TextView v = new TextView(this);
                v.setText(r.value);
                v.setTextSize(r.big ? 17 : 13);
                v.setTextColor(r.big ? 0xFF4D9CFF : 0xFFE8EDF4);
                v.setTypeface(Typeface.MONOSPACE, r.big ? Typeface.BOLD : Typeface.NORMAL);
                v.setTextIsSelectable(true);
                v.setLineSpacing(dp(2), 1f);
                v.setOnLongClickListener(x -> {
                    ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    cm.setPrimaryClip(ClipData.newPlainText(r.key, r.value));
                    Toast.makeText(this, "已复制 " + r.key, Toast.LENGTH_SHORT).show();
                    return true;
                });
                card.addView(v);
            }
            content.addView(card);
        }

        actions.setVisibility(View.VISIBLE);
        scroll.post(() -> scroll.scrollTo(0, 0));
    }
}