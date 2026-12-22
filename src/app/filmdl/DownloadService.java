package app.filmdl;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.IBinder;
import android.provider.MediaStore;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.HashMap;
import java.util.Map;

/** Foreground service running one download job; survives screen-off. */
public class DownloadService extends Service {

    public interface UiListener { void onStateChanged(); }

    // Shared state read by MainActivity.
    public static volatile boolean running;
    public static volatile boolean paused;
    public static volatile String status = "";
    public static volatile int doneSegments;
    public static volatile int totalSegments = -1;
    public static volatile long bytes;
    public static volatile long speed;
    public static volatile Uri finishedUri;
    public static volatile String finishedMime = "";
    public static volatile String finishedName = "";
    public static volatile UiListener uiListener;

    private static final String CHANNEL = "download";
    private static final int NOTIF_ID = 7;
    private Downloader downloader;
    private Thread worker;
    private long lastNotifAt;

    static void notifyUi() {
        UiListener l = uiListener;
        if (l != null) l.onStateChanged();
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) return START_NOT_STICKY;
        String action = intent.getAction();
        if ("pause".equals(action)) {
            if (downloader != null) { downloader.setPaused(true); paused = true; }
            status = "متوقف شد (موقت)";
            updateNotification();
            notifyUi();
            return START_STICKY;
        }
        if ("resume".equals(action)) {
            if (downloader != null) { downloader.setPaused(false); paused = false; }
            status = "در حال دانلود…";
            updateNotification();
            notifyUi();
            return START_STICKY;
        }
        if ("cancel".equals(action)) {
            if (downloader != null) downloader.cancel();
            return START_STICKY;
        }
        if (running) return START_STICKY;

        final String variantUrl = intent.getStringExtra("variantUrl");
        final String audioUrl = intent.getStringExtra("audioUrl");
        final String fileName = intent.getStringExtra("fileName");
        final String referer = intent.getStringExtra("referer");
        if (variantUrl == null) return START_NOT_STICKY;

        running = true;
        paused = false;
        finishedUri = null;
        status = "شروع دانلود…";
        doneSegments = 0;
        totalSegments = -1;
        bytes = 0;
        speed = 0;
        createChannel();
        startForeground(NOTIF_ID, buildNotification());
        notifyUi();

        worker = new Thread(new Runnable() {
            public void run() {
                try {
                    runJob(variantUrl, audioUrl, fileName, referer);
                } catch (Downloader.Cancelled c) {
                    status = "دانلود لغو شد. فایل ناقص توی Downloads/FilmDL موند؛ "
                        + "با همون کیفیت دوباره بزنی از ادامه‌ش می‌ره.";
                } catch (Exception e) {
                    String msg = e.getMessage();
                    status = "خطا: " + (msg == null ? e.toString() : msg)
                        + " — دوباره بزنی از ادامه‌ش می‌ره.";
                } finally {
                    running = false;
                    paused = false;
                    updateNotification();
                    notifyUi();
                    stopForeground(false);
                    stopSelf();
                }
            }
        }, "filmdl-download");
        worker.start();
        return START_STICKY;
    }

    private Map<String, String> headers(String referer, String url) {
        Map<String, String> h = new HashMap<String, String>();
        if (referer != null && referer.trim().length() > 0) {
            h.put("Referer", referer.trim());
        }
        return h;
    }

    private void runJob(String variantUrl, String audioUrl, String fileName,
                        String referer) throws Exception {
        SharedPreferences prefs = getSharedPreferences("job", MODE_PRIVATE);
        Map<String, String> headers = headers(referer, variantUrl);
        downloader = new Downloader(headers);

        // Probe the media playlist to pick the right extension.
        String text = Net.getText(variantUrl, headers);
        if (!Hls.looksLikePlaylist(text) || Hls.isMaster(text)) {
            throw new IOException("لینک کیفیت معتبر نیست.");
        }
        Hls.Media media = Hls.parseMedia(text, variantUrl);
        String ext = media.hasInitSegment ? "mp4" : "ts";
        String mime = media.hasInitSegment ? "video/mp4" : "video/MP2T";
        String safeName = sanitize(fileName);
        String displayName = safeName + "." + ext;

        // Resume only when the same variant + name was left unfinished.
        boolean resume = variantUrl.equals(prefs.getString("variantUrl", ""))
            && displayName.equals(prefs.getString("displayName", ""))
            && !prefs.getBoolean("finished", true)
            && prefs.getString("videoUri", null) != null;
        Uri videoUri;
        int startSegment = 0;
        long alreadyBytes = 0;
        if (resume) {
            videoUri = Uri.parse(prefs.getString("videoUri", null));
            startSegment = prefs.getInt("doneSegments", 0);
            alreadyBytes = prefs.getLong("bytes", 0);
            if (media.isLive()) { startSegment = 0; alreadyBytes = 0; resume = false; }
        } else {
            // Fresh start: drop the old unfinished partial file, if any.
            String old = prefs.getString("videoUri", null);
            if (old != null && !prefs.getBoolean("finished", true)) {
                try { getContentResolver().delete(Uri.parse(old), null, null); }
                catch (Exception ignored) {}
            }
            videoUri = createDownload(displayName, mime);
        }
        prefs.edit()
            .putString("variantUrl", variantUrl)
            .putString("audioUrl", audioUrl == null ? "" : audioUrl)
            .putString("displayName", displayName)
            .putString("videoUri", videoUri.toString())
            .putBoolean("finished", false)
            .putInt("doneSegments", startSegment)
            .putLong("bytes", alreadyBytes)
            .apply();

        status = resume && startSegment > 0
            ? "ادامه‌ی دانلود از سگمنت " + startSegment + "…"
            : "در حال دانلود…";
        notifyUi();

        final SharedPreferences p = prefs;
        OutputStream out = openAppend(videoUri, resume);
        try {
            downloader.download(variantUrl, out, startSegment, alreadyBytes,
                new Downloader.Listener() {
                    public void onProgress(int done, int total, long b, long sp) {
                        doneSegments = done;
                        totalSegments = total;
                        bytes = b;
                        speed = sp;
                        p.edit().putInt("doneSegments", done).putLong("bytes", b).apply();
                        maybeUpdateNotification();
                        notifyUi();
                    }
                });
        } finally {
            out.close();
        }

        Uri audioUri = null;
        if (audioUrl != null && audioUrl.length() > 0) {
            status = "دانلود صدا…";
            notifyUi();
            String aText = Net.getText(audioUrl, headers);
            Hls.Media aMedia = Hls.parseMedia(aText, audioUrl);
            String aExt = aMedia.hasInitSegment ? "m4a" : "ts";
            String aMime = aMedia.hasInitSegment ? "audio/mp4" : "video/MP2T";
            audioUri = createDownload(safeName + "-audio." + aExt, aMime);
            OutputStream aOut = openAppend(audioUri, false);
            try {
                downloader.download(audioUrl, aOut, 0, 0, new Downloader.Listener() {
                    public void onProgress(int done, int total, long b, long sp) {
                        status = "دانلود صدا: " + done + "/" + total;
                        maybeUpdateNotification();
                        notifyUi();
                    }
                });
            } finally {
                aOut.close();
            }
        }

        // Best-effort remux .ts -> .mp4 so gallery/players open it directly.
        Uri finalUri = videoUri;
        String finalMime = mime;
        String finalName = displayName;
        if ("ts".equals(ext)) {
            status = "تبدیل به MP4…";
            notifyUi();
            Uri mp4 = Remuxer.tryRemux(this, videoUri, audioUri,
                safeName + ".mp4", new Remuxer.SinkFactory() {
                    public Uri create(String name, String m) throws IOException {
                        return createDownload(name, m);
                    }
                    public void delete(Uri u) {
                        try { getContentResolver().delete(u, null, null); }
                        catch (Exception ignored) {}
                    }
                });
            if (mp4 != null) {
                try { getContentResolver().delete(videoUri, null, null); }
                catch (Exception ignored) {}
                if (audioUri != null) {
                    try { getContentResolver().delete(audioUri, null, null); }
                    catch (Exception ignored) {}
                }
                finalUri = mp4;
                finalMime = "video/mp4";
                finalName = safeName + ".mp4";
            }
        }

        prefs.edit().putBoolean("finished", true).apply();
        finishedUri = finalUri;
        finishedMime = finalMime;
        finishedName = finalName;
        status = "تمام شد: " + finalName + " (" + Fmt.bytes(bytes)
            + ") توی Downloads/FilmDL"
            + (finalName.endsWith(".ts") ? " — با VLC یا MX Player بازش کن." : "");
        notifyUi();
    }

    private Uri createDownload(String displayName, String mime) throws IOException {
        ContentValues v = new ContentValues();
        v.put(MediaStore.Downloads.DISPLAY_NAME, displayName);
        v.put(MediaStore.Downloads.MIME_TYPE, mime);
        v.put(MediaStore.Downloads.RELATIVE_PATH, "Download/FilmDL");
        Uri uri = getContentResolver().insert(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
        if (uri == null) throw new IOException("ساخت فایل در Downloads ناموفق بود.");
        return uri;
    }

    private OutputStream openAppend(Uri uri, boolean append) throws IOException {
        android.os.ParcelFileDescriptor pfd = getContentResolver()
            .openFileDescriptor(uri, append ? "wa" : "w");
        if (pfd == null) throw new IOException("باز کردن فایل خروجی ناموفق بود.");
        return new FileOutputStream(pfd.getFileDescriptor()) {
            @Override public void close() throws IOException {
                super.close();
                pfd.close();
            }
        };
    }

    static String sanitize(String name) {
        if (name == null) name = "";
        name = name.trim().replaceAll("[\\\\/:*?\"<>|]", "_");
        if (name.length() == 0) name = "film";
        if (name.length() > 80) name = name.substring(0, 80);
        return name;
    }

    // ---- notification ----
    private void createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL,
                "دانلود فیلم", NotificationManager.IMPORTANCE_LOW);
            NotificationManager nm = (NotificationManager)
                getSystemService(Context.NOTIFICATION_SERVICE);
            nm.createNotificationChannel(ch);
        }
    }

    private PendingIntent actionIntent(String action, int code) {
        Intent i = new Intent(this, DownloadService.class).setAction(action);
        return PendingIntent.getService(this, code, i,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private Notification buildNotification() {
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent content = PendingIntent.getActivity(this, 0, open,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
            ? new Notification.Builder(this, CHANNEL)
            : new Notification.Builder(this);
        b.setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("دانلود فیلم")
            .setContentText(status)
            .setContentIntent(content)
            .setOngoing(running);
        if (running && totalSegments > 0) {
            b.setProgress(totalSegments, doneSegments, false);
        } else if (running) {
            b.setProgress(0, 0, true);
        }
        if (running) {
            if (paused) {
                b.addAction(android.R.drawable.ic_media_play, "ادامه",
                    actionIntent("resume", 1));
            } else {
                b.addAction(android.R.drawable.ic_media_pause, "مکث",
                    actionIntent("pause", 2));
            }
            b.addAction(android.R.drawable.ic_menu_close_clear_cancel, "لغو",
                actionIntent("cancel", 3));
        }
        return b.build();
    }

    private void maybeUpdateNotification() {
        long now = System.currentTimeMillis();
        if (now - lastNotifAt < 1000) return;
        lastNotifAt = now;
        updateNotification();
    }

    private void updateNotification() {
        NotificationManager nm = (NotificationManager)
            getSystemService(Context.NOTIFICATION_SERVICE);
        nm.notify(NOTIF_ID, buildNotification());
    }
}
