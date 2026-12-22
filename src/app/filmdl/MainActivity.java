package app.filmdl;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class MainActivity extends Activity {

    private static final int BG = Color.rgb(11, 18, 32);
    private static final int CARD = Color.rgb(22, 33, 58);
    private static final int GOLD = Color.rgb(212, 175, 55);
    private static final int TEXT = Color.rgb(240, 244, 252);
    private static final int MUTED = Color.rgb(160, 172, 196);

    private EditText linkField;
    private EditText refererField;
    private EditText nameField;
    private TextView infoView;
    private TextView statusView;
    private RadioGroup qualityGroup;
    private Button downloadButton;
    private Button pauseButton;
    private Button cancelButton;
    private Button openButton;
    private ProgressBar progressBar;

    private Hls.Master master;
    private String singleVariantUrl; // when the link is already a media playlist
    private double durationSeconds;
    private boolean live;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        buildUi();
        handleIntent(getIntent());
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                    != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(
                new String[]{"android.permission.POST_NOTIFICATIONS"}, 1);
        }
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleIntent(intent);
    }

    @Override protected void onResume() {
        super.onResume();
        DownloadService.uiListener = new DownloadService.UiListener() {
            public void onStateChanged() {
                runOnUiThread(new Runnable() {
                    public void run() { refreshState(); }
                });
            }
        };
        maybeFillFromClipboard();
        refreshState();
    }

    @Override protected void onPause() {
        super.onPause();
        DownloadService.uiListener = null;
    }

    private void handleIntent(Intent intent) {
        if (intent == null) return;
        String text = null;
        if (Intent.ACTION_SEND.equals(intent.getAction())) {
            text = intent.getStringExtra(Intent.EXTRA_TEXT);
        } else if (Intent.ACTION_VIEW.equals(intent.getAction())
                && intent.getData() != null) {
            text = intent.getData().toString();
        }
        String url = extractUrl(text);
        if (url != null) {
            linkField.setText(url);
            probe();
        }
    }

    static String extractUrl(String text) {
        if (text == null) return null;
        Matcher m = Pattern.compile("https?://\\S+").matcher(text);
        String first = null;
        while (m.find()) {
            String u = m.group().replaceAll("[\"'<>)]+$", "");
            if (first == null) first = u;
            if (u.toLowerCase().contains(".m3u8")) return u;
        }
        return first;
    }

    private void maybeFillFromClipboard() {
        if (linkField.getText().toString().trim().length() > 0) return;
        ClipboardManager cm = (ClipboardManager)
            getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null || !cm.hasPrimaryClip()) return;
        ClipData clip = cm.getPrimaryClip();
        if (clip == null || clip.getItemCount() == 0) return;
        CharSequence t = clip.getItemAt(0).coerceToText(this);
        String url = extractUrl(t == null ? null : t.toString());
        if (url != null && url.toLowerCase().contains(".m3u8")) {
            linkField.setText(url);
        }
    }

    // ---------- UI ----------
    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private TextView label(String text, int size, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(size);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private EditText field(String hint, boolean ltr) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setHintTextColor(MUTED);
        e.setTextColor(TEXT);
        e.setBackgroundColor(CARD);
        e.setPadding(dp(12), dp(10), dp(12), dp(10));
        e.setSingleLine(true);
        if (ltr) {
            e.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_URI);
            e.setTextDirection(View.TEXT_DIRECTION_LTR);
            e.setGravity(Gravity.LEFT | Gravity.CENTER_VERTICAL);
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(6);
        e.setLayoutParams(lp);
        return e;
    }

    private Button button(String text, boolean primary) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(primary ? Color.rgb(20, 16, 4) : TEXT);
        b.setBackgroundColor(primary ? GOLD : CARD);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMarginStart(dp(4));
        lp.setMarginEnd(dp(4));
        lp.topMargin = dp(8);
        b.setLayoutParams(lp);
        return b;
    }

    private LinearLayout row(Button... buttons) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        for (Button b : buttons) r.addView(b);
        return r;
    }

    private void buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(16), dp(16), dp(24));
        root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        scroll.addView(root);

        TextView title = label("دانلود فیلم", 26, GOLD, true);
        root.addView(title);
        TextView sub = label(
            "لینک m3u8 رو بده، کیفیت کمتر رو انتخاب کن تا سریع‌تر دانلود بشه.",
            14, MUTED, false);
        sub.setPadding(0, dp(4), 0, dp(10));
        root.addView(sub);

        root.addView(label("لینک m3u8", 14, TEXT, true));
        linkField = field("https://…/playlist.m3u8", true);
        root.addView(linkField);

        Button paste = button("چسباندن", false);
        paste.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                ClipboardManager cm = (ClipboardManager)
                    getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null && cm.hasPrimaryClip()
                        && cm.getPrimaryClip().getItemCount() > 0) {
                    CharSequence t = cm.getPrimaryClip().getItemAt(0)
                        .coerceToText(MainActivity.this);
                    String url = extractUrl(t == null ? null : t.toString());
                    if (url != null) linkField.setText(url);
                }
            }
        });
        Button probeBtn = button("بررسی کیفیت‌ها", true);
        probeBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { probe(); }
        });
        root.addView(row(paste, probeBtn));

        root.addView(label("اسم فایل", 14, TEXT, true));
        nameField = field("film", false);
        nameField.setText("film");
        root.addView(nameField);

        root.addView(label("Referer (اختیاری، اگه سایت لازم داشت)", 13, MUTED, false));
        refererField = field("https://site.example/", true);
        root.addView(refererField);

        infoView = label("", 14, MUTED, false);
        infoView.setPadding(0, dp(12), 0, 0);
        root.addView(infoView);

        qualityGroup = new RadioGroup(this);
        qualityGroup.setOrientation(RadioGroup.VERTICAL);
        root.addView(qualityGroup);

        downloadButton = button("دانلود", true);
        downloadButton.setEnabled(false);
        downloadButton.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { startDownload(); }
        });
        root.addView(row(downloadButton));

        pauseButton = button("مکث", false);
        pauseButton.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                Intent i = new Intent(MainActivity.this, DownloadService.class)
                    .setAction(DownloadService.paused ? "resume" : "pause");
                startService(i);
            }
        });
        cancelButton = button("لغو", false);
        cancelButton.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                startService(new Intent(MainActivity.this, DownloadService.class)
                    .setAction("cancel"));
            }
        });
        root.addView(row(pauseButton, cancelButton));

        progressBar = new ProgressBar(this, null,
            android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.topMargin = dp(14);
        progressBar.setLayoutParams(plp);
        root.addView(progressBar);

        statusView = label("", 14, TEXT, false);
        statusView.setPadding(0, dp(8), 0, 0);
        root.addView(statusView);

        openButton = button("باز کردن فایل", true);
        openButton.setVisibility(View.GONE);
        openButton.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { openFinished(); }
        });
        root.addView(row(openButton));

        TextView note = label(
            "فایل توی Downloads/FilmDL ذخیره می‌شه. دانلود با صفحه‌ی خاموش هم "
            + "ادامه داره و اگه قطع شد، با همون کیفیت دوباره بزنی از ادامه‌ش می‌ره.",
            12, MUTED, false);
        note.setPadding(0, dp(16), 0, 0);
        root.addView(note);

        setContentView(scroll);
    }

    // ---------- probe ----------
    private Map<String, String> headers() {
        Map<String, String> h = new HashMap<String, String>();
        String ref = refererField.getText().toString().trim();
        if (ref.length() > 0) h.put("Referer", ref);
        return h;
    }

    private void probe() {
        final String url = extractUrl(linkField.getText().toString().trim());
        if (url == null) {
            toast("اول لینک m3u8 رو وارد کن.");
            return;
        }
        linkField.setText(url);
        infoView.setText("در حال بررسی…");
        qualityGroup.removeAllViews();
        downloadButton.setEnabled(false);
        master = null;
        singleVariantUrl = null;
        final Map<String, String> headers = headers();
        new Thread(new Runnable() {
            public void run() {
                try {
                    Net.Response r = Net.get(url, headers);
                    String text = new String(r.body, "UTF-8");
                    if (!Hls.looksLikePlaylist(text)) {
                        throw new Exception("این لینک پلی‌لیست m3u8 نیست.");
                    }
                    if (Hls.isMaster(text)) {
                        final Hls.Master m = Hls.parseMaster(text, r.finalUrl);
                        if (m.variants.isEmpty()) {
                            throw new Exception("هیچ کیفیتی توی این لینک پیدا نشد.");
                        }
                        // Duration per variant (cheap text fetches, parallel)
                        // so the size shown beside each quality is accurate.
                        final double[] durations =
                            new double[m.variants.size()];
                        final boolean[] liveFlags =
                            new boolean[m.variants.size()];
                        Thread[] threads = new Thread[m.variants.size()];
                        for (int i = 0; i < threads.length; i++) {
                            final int idx = i;
                            threads[i] = new Thread(new Runnable() {
                                public void run() {
                                    try {
                                        String t = Net.getText(
                                            m.variants.get(idx).url, headers);
                                        Hls.Media media = Hls.parseMedia(t,
                                            m.variants.get(idx).url);
                                        durations[idx] = media.totalDuration;
                                        liveFlags[idx] = media.isLive();
                                    } catch (Exception ignored) {}
                                }
                            });
                            threads[i].start();
                        }
                        for (Thread t : threads) t.join();
                        int def = Hls.pickDefaultIndex(m.variants);
                        final double dur = durations[def];
                        final boolean isLive = liveFlags[def];
                        final long[] estimates =
                            new long[m.variants.size()];
                        for (int i = 0; i < estimates.length; i++) {
                            double d = durations[i] > 0 ? durations[i] : dur;
                            estimates[i] = m.variants.get(i).estimatedBytes(d);
                            if (estimates[i] <= 0 && !isLive) {
                                estimates[i] = estimateBySampling(
                                    m.variants.get(i).url, headers);
                            }
                        }
                        runOnUiThread(new Runnable() {
                            public void run() {
                                showVariants(m, dur, isLive, estimates);
                            }
                        });
                    } else {
                        Hls.Media media = Hls.parseMedia(text, r.finalUrl);
                        final double dur = media.totalDuration;
                        final boolean isLive = media.isLive();
                        final int segs = media.segments.size();
                        final long estBytes = isLive ? -1
                            : estimateBySampling(r.finalUrl, headers);
                        final String finalUrl = r.finalUrl;
                        runOnUiThread(new Runnable() {
                            public void run() {
                                singleVariantUrl = finalUrl;
                                durationSeconds = dur;
                                live = isLive;
                                infoView.setText(isLive
                                    ? "استریم زنده‌ست؛ دانلود تا وقتی لغو کنی ادامه داره."
                                    : "تک‌کیفیت • مدت " + Fmt.duration(dur)
                                        + " • " + segs + " سگمنت");
                                RadioButton rb = qualityRadio(
                                    "کیفیت پیش‌فرض (تک‌کیفیت)"
                                    + (estBytes > 0
                                        ? " • حجم حدود " + Fmt.bytes(estBytes)
                                        : " • حجم نامشخص"), 0);
                                qualityGroup.addView(rb);
                                rb.setChecked(true);
                                downloadButton.setEnabled(true);
                            }
                        });
                    }
                } catch (final Exception e) {
                    runOnUiThread(new Runnable() {
                        public void run() {
                            infoView.setText("خطا: " + e.getMessage());
                        }
                    });
                }
            }
        }, "filmdl-probe").start();
    }

    private RadioButton qualityRadio(String text, int id) {
        RadioButton rb = new RadioButton(this);
        rb.setId(id + 1000);
        rb.setText(text);
        rb.setTextColor(TEXT);
        rb.setTextSize(16);
        rb.setPadding(dp(8), dp(8), dp(8), dp(8));
        return rb;
    }


    /**
     * Estimate total size by HEAD-sampling up to 3 segments
     * (first/middle/last) and scaling by duration. -1 when unknown.
     */
    private long estimateBySampling(String mediaUrl,
                                    Map<String, String> headers) {
        try {
            String text = Net.getText(mediaUrl, headers);
            Hls.Media media = Hls.parseMedia(text, mediaUrl);
            if (media.segments.isEmpty() || media.totalDuration <= 0) return -1;
            int n = media.segments.size();
            int[] idx = n == 1 ? new int[]{0}
                : new int[]{0, n / 2, n - 1};
            double bytesPerSec = 0;
            int samples = 0;
            for (int i : idx) {
                Hls.Segment seg = media.segments.get(i);
                if (seg.duration <= 0) continue;
                long len = seg.byteRangeLength > 0 ? seg.byteRangeLength
                    : Net.contentLength(seg.url, headers);
                if (len > 0) {
                    bytesPerSec += len / seg.duration;
                    samples++;
                }
            }
            if (samples == 0) return -1;
            return (long) (bytesPerSec / samples * media.totalDuration);
        } catch (Exception e) {
            return -1;
        }
    }

    private void showVariants(Hls.Master m, double dur, boolean isLive,
                              long[] estimates) {
        master = m;
        singleVariantUrl = null;
        durationSeconds = dur;
        live = isLive;
        infoView.setText((isLive
                ? "استریم زنده‌ست؛ دانلود تا وقتی لغو کنی ادامه داره."
                : "مدت فیلم " + Fmt.duration(dur))
            + "\nپیش‌فرض 360p انتخاب شده تا سریع‌تر دانلود بشه؛ می‌تونی عوضش کنی.");
        qualityGroup.removeAllViews();
        List<Hls.Variant> variants = m.variants;
        for (int i = 0; i < variants.size(); i++) {
            Hls.Variant v = variants.get(i);
            StringBuilder sb = new StringBuilder();
            sb.append(v.qualityLabel());
            if (v.width > 0 && v.height > 0) {
                sb.append(" (").append(v.width).append("x").append(v.height)
                    .append(")");
            }
            if (v.effectiveBandwidth() > 0) {
                sb.append(" • ").append(v.effectiveBandwidth() / 1000)
                    .append(" kbps");
            }
            long est = estimates != null && i < estimates.length
                ? estimates[i] : v.estimatedBytes(dur);
            if (est > 0 && !isLive) {
                sb.append(" • حجم حدود ").append(Fmt.bytes(est));
            } else if (!isLive) {
                sb.append(" • حجم نامشخص");
            }
            if (m.audioFor(v) != null) sb.append(" • صدا جدا");
            qualityGroup.addView(qualityRadio(sb.toString(), i));
        }
        int def = Hls.pickDefaultIndex(variants);
        if (def >= 0) qualityGroup.check(def + 1000);
        downloadButton.setEnabled(true);
    }

    // ---------- download ----------
    private void startDownload() {
        String variantUrl;
        String audioUrl = "";
        if (singleVariantUrl != null) {
            variantUrl = singleVariantUrl;
        } else if (master != null) {
            int checked = qualityGroup.getCheckedRadioButtonId() - 1000;
            if (checked < 0 || checked >= master.variants.size()) {
                toast("اول کیفیت رو انتخاب کن.");
                return;
            }
            Hls.Variant v = master.variants.get(checked);
            variantUrl = v.url;
            Hls.AudioRendition a = master.audioFor(v);
            if (a != null) audioUrl = a.url;
        } else {
            toast("اول «بررسی کیفیت‌ها» رو بزن.");
            return;
        }
        Intent i = new Intent(this, DownloadService.class);
        i.putExtra("variantUrl", variantUrl);
        i.putExtra("audioUrl", audioUrl);
        i.putExtra("fileName", nameField.getText().toString());
        i.putExtra("referer", refererField.getText().toString());
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
        else startService(i);
    }

    private void refreshState() {
        boolean running = DownloadService.running;
        pauseButton.setEnabled(running);
        pauseButton.setText(DownloadService.paused ? "ادامه" : "مکث");
        cancelButton.setEnabled(running);
        downloadButton.setEnabled(!running
            && (master != null || singleVariantUrl != null));
        if (DownloadService.totalSegments > 0) {
            progressBar.setIndeterminate(false);
            progressBar.setProgress((int) (100L * DownloadService.doneSegments
                / DownloadService.totalSegments));
        } else {
            progressBar.setIndeterminate(running);
            if (!running && DownloadService.finishedUri != null) {
                progressBar.setProgress(100);
            }
        }
        StringBuilder sb = new StringBuilder(DownloadService.status);
        if (running) {
            sb.append("\n").append(Fmt.bytes(DownloadService.bytes));
            if (DownloadService.totalSegments > 0) {
                sb.append(" • سگمنت ").append(DownloadService.doneSegments)
                    .append("/").append(DownloadService.totalSegments);
            }
            String sp = Fmt.speed(DownloadService.speed);
            if (sp.length() > 0) sb.append(" • ").append(sp);
        }
        statusView.setText(sb.toString());
        openButton.setVisibility(DownloadService.finishedUri != null && !running
            ? View.VISIBLE : View.GONE);
    }

    private void openFinished() {
        Uri uri = DownloadService.finishedUri;
        if (uri == null) return;
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(uri, DownloadService.finishedMime);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(i);
        } catch (Exception e) {
            toast("پلیری برای باز کردنش پیدا نشد؛ با VLC یا MX Player بازش کن.");
        }
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
    }
}
