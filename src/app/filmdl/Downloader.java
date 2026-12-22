package app.filmdl;

import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Downloads an HLS media playlist into one file: segments fetched with a
 * small parallel window, written strictly in order, AES-128 decrypted when
 * needed. Supports resume (startSegment), pause/cancel, and live playlists
 * (keeps polling until cancelled). Pure Java.
 */
public final class Downloader {

    public interface Listener {
        /** totalSegments = -1 for live. */
        void onProgress(int doneSegments, int totalSegments, long bytesWritten,
                        long speedBytesPerSec);
    }

    public static final class Cancelled extends IOException {
        public Cancelled() { super("دانلود لغو شد."); }
    }

    private final Map<String, String> headers;
    private final Map<String, byte[]> keyCache = new HashMap<String, byte[]>();
    private volatile boolean cancelled;
    private volatile boolean paused;
    private long bytesWritten;
    private long speedWindowStart;
    private long speedWindowBytes;
    private long currentSpeed;

    public Downloader(Map<String, String> headers) {
        this.headers = headers;
    }

    public void cancel() { cancelled = true; paused = false; }
    public void setPaused(boolean p) { paused = p; }
    public boolean isPaused() { return paused; }
    public long bytesWritten() { return bytesWritten; }

    private void checkState() throws IOException {
        while (paused && !cancelled) {
            try { Thread.sleep(200); } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new Cancelled();
            }
        }
        if (cancelled) throw new Cancelled();
    }

    private byte[] fetchWithRetry(String url, long off, long len) throws IOException {
        IOException last = null;
        for (int attempt = 0; attempt < 4; attempt++) {
            checkState();
            try {
                return Net.get(url, headers, off, len).body;
            } catch (IOException e) {
                last = e;
                try { Thread.sleep(600L * (attempt + 1)); }
                catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw new Cancelled();
                }
            }
        }
        throw last != null ? last : new IOException("دانلود سگمنت ناموفق بود.");
    }

    private byte[] keyFor(String keyUrl) throws IOException {
        byte[] k = keyCache.get(keyUrl);
        if (k == null) {
            k = fetchWithRetry(keyUrl, -1, -1);
            if (k.length != 16) {
                throw new IOException("کلید رمزنگاری نامعتبر است (" + k.length + " بایت).");
            }
            keyCache.put(keyUrl, k);
        }
        return k;
    }

    byte[] decrypt(byte[] data, Hls.Segment s) throws IOException {
        if (s.keyUrl == null) return data;
        try {
            byte[] iv = s.keyIv != null ? s.keyIv : Hls.ivForSequence(s.sequence);
            Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
            cipher.init(Cipher.DECRYPT_MODE,
                new SecretKeySpec(keyFor(s.keyUrl), "AES"), new IvParameterSpec(iv));
            return cipher.doFinal(data);
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("رمزگشایی سگمنت ناموفق بود: " + e.getMessage());
        }
    }

    private byte[] fetchSegment(final Hls.Segment s) throws IOException {
        byte[] data = fetchWithRetry(s.url, s.byteRangeOffset, s.byteRangeLength);
        return decrypt(data, s);
    }

    private void writeCounted(OutputStream out, byte[] data) throws IOException {
        out.write(data);
        bytesWritten += data.length;
        long now = System.currentTimeMillis();
        if (speedWindowStart == 0) {
            speedWindowStart = now;
            speedWindowBytes = bytesWritten;
        } else if (now - speedWindowStart >= 1000) {
            currentSpeed = (bytesWritten - speedWindowBytes) * 1000
                / Math.max(1, now - speedWindowStart);
            speedWindowStart = now;
            speedWindowBytes = bytesWritten;
        }
    }

    /**
     * Download a media playlist.
     *
     * @param playlistUrl media playlist URL (refetched for live streams)
     * @param out         destination, appended by the caller when resuming
     * @param startSegment index of the first segment to download (resume)
     * @param alreadyBytes bytes already in the file (for progress/speed)
     * @return number of segments downloaded in this call (total done = start + return)
     */
    public int download(String playlistUrl, OutputStream out, int startSegment,
                        long alreadyBytes, Listener listener) throws IOException {
        bytesWritten = alreadyBytes;
        speedWindowStart = 0;
        currentSpeed = 0;
        String text = Net.getText(playlistUrl, headers);
        if (!Hls.looksLikePlaylist(text)) {
            throw new IOException("این لینک پلی‌لیست m3u8 نیست.");
        }
        if (Hls.isMaster(text)) {
            throw new IOException("این لینک مستر است؛ اول کیفیت را انتخاب کن.");
        }
        Hls.Media media = Hls.parseMedia(text, playlistUrl);
        if (media.isLive()) {
            return downloadLive(playlistUrl, media, out, startSegment, listener);
        }
        int total = media.segments.size();
        int done = downloadRange(media, startSegment, total, out, listener, total);
        out.flush();
        return done;
    }

    private int downloadRange(Hls.Media media, int from, int to, OutputStream out,
                              Listener listener, int totalForProgress) throws IOException {
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            Queue<Future<byte[]>> window = new ArrayDeque<Future<byte[]>>();
            Queue<Hls.Segment> windowSegs = new ArrayDeque<Hls.Segment>();
            int nextToQueue = from;
            int done = 0;
            while (from + done < to) {
                checkState();
                while (nextToQueue < to && window.size() < 6) {
                    final Hls.Segment s = media.segments.get(nextToQueue);
                    // Init segment (fMP4) is written in order, fetched with its segment.
                    windowSegs.add(s);
                    window.add(pool.submit(new Callable<byte[]>() {
                        public byte[] call() throws Exception {
                            byte[] seg = fetchSegment(s);
                            if (s.mapUrl == null) return seg;
                            byte[] init = fetchWithRetry(s.mapUrl,
                                s.mapByteRangeOffset, s.mapByteRangeLength);
                            byte[] both = new byte[init.length + seg.length];
                            System.arraycopy(init, 0, both, 0, init.length);
                            System.arraycopy(seg, 0, both, init.length, seg.length);
                            return both;
                        }
                    }));
                    nextToQueue++;
                }
                Future<byte[]> f = window.poll();
                windowSegs.poll();
                byte[] data;
                try {
                    data = f.get();
                } catch (Exception e) {
                    if (cancelled) throw new Cancelled();
                    Throwable cause = e.getCause() != null ? e.getCause() : e;
                    if (cause instanceof IOException) throw (IOException) cause;
                    throw new IOException(String.valueOf(cause.getMessage()));
                }
                checkState();
                writeCounted(out, data);
                done++;
                if (listener != null) {
                    listener.onProgress(from + done, totalForProgress,
                        bytesWritten, currentSpeed);
                }
            }
            return done;
        } finally {
            pool.shutdownNow();
        }
    }

    private int downloadLive(String playlistUrl, Hls.Media first, OutputStream out,
                             int startSegment, Listener listener) throws IOException {
        // Resume is not meaningful for live; record from the current edge.
        long nextSequence = first.mediaSequence;
        int done = 0;
        Hls.Media media = first;
        while (true) {
            checkState();
            int fromIdx = -1;
            for (int i = 0; i < media.segments.size(); i++) {
                if (media.segments.get(i).sequence >= nextSequence) { fromIdx = i; break; }
            }
            if (fromIdx >= 0) {
                int n = downloadRange(media, fromIdx, media.segments.size(),
                    out, listener, -1);
                done += n;
                nextSequence = media.segments.get(media.segments.size() - 1).sequence + 1;
                out.flush();
            }
            if (media.endList) return done;
            try { Thread.sleep(3000); } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new Cancelled();
            }
            checkState();
            String text = Net.getText(playlistUrl, headers);
            media = Hls.parseMedia(text, playlistUrl);
        }
    }
}
