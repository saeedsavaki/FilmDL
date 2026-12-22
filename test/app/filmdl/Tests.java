package app.filmdl;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** JVM tests: parser, quality/size logic, AES-128, resume, live-edge, HTTP integration. */
public class Tests {
    static int passed, failed;

    static void check(String name, boolean cond) {
        if (cond) { passed++; System.out.println("ok   " + name); }
        else { failed++; System.out.println("FAIL " + name); }
    }

    static void eq(String name, Object a, Object b) {
        check(name + " [" + a + " == " + b + "]",
            a == null ? b == null : a.equals(b));
    }

    public static void main(String[] args) throws Exception {
        parserTests();
        httpTests();
        System.out.println("\n" + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }

    static void parserTests() {
        String master = "#EXTM3U\n"
            + "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aud\",NAME=\"fa\",LANGUAGE=\"fa\","
            + "DEFAULT=YES,URI=\"audio/fa.m3u8\"\n"
            + "#EXT-X-STREAM-INF:BANDWIDTH=5000000,AVERAGE-BANDWIDTH=4500000,"
            + "RESOLUTION=1920x1080,CODECS=\"avc1.640028,mp4a.40.2\",AUDIO=\"aud\"\n"
            + "1080/index.m3u8\n"
            + "#EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360,"
            + "CODECS=\"avc1.4d401e,mp4a.40.2\",AUDIO=\"aud\"\n"
            + "../360/index.m3u8?token=abc\n"
            + "#EXT-X-STREAM-INF:BANDWIDTH=2500000,RESOLUTION=1280x720\n"
            + "720/index.m3u8\n"
            + "#EXT-X-STREAM-INF:BANDWIDTH=1400000,RESOLUTION=854x480\n"
            + "480/index.m3u8\n";
        Hls.Master m = Hls.parseMaster(master, "https://cdn.example.com/v/master.m3u8");
        eq("variant count", m.variants.size(), 4);
        eq("sorted lowest first", m.variants.get(0).height, 360);
        eq("sorted highest last", m.variants.get(3).height, 1080);
        eq("relative resolved", m.variants.get(0).url,
            "https://cdn.example.com/360/index.m3u8?token=abc");
        eq("default is 360p", Hls.pickDefaultIndex(m.variants), 0);
        eq("quality label", m.variants.get(1).qualityLabel(), "480p");
        // Size beside quality: average bandwidth preferred.
        eq("estimate 1080p 1h", m.variants.get(3).estimatedBytes(3600),
            4500000L / 8 * 3600);
        eq("estimate 360p 1h", m.variants.get(0).estimatedBytes(3600),
            800000L / 8 * 3600);
        check("360p much smaller than 1080p",
            m.variants.get(0).estimatedBytes(3600)
                < m.variants.get(3).estimatedBytes(3600) / 5);
        Hls.AudioRendition a = m.audioFor(m.variants.get(0));
        check("audio rendition found", a != null
            && a.url.equals("https://cdn.example.com/v/audio/fa.m3u8"));
        check("no audio group -> null", m.audioFor(m.variants.get(2)) == null);

        // No 360p: default is closest to 360p (240/480 tie -> lower).
        Hls.Master m2 = Hls.parseMaster("#EXTM3U\n"
            + "#EXT-X-STREAM-INF:BANDWIDTH=300000,RESOLUTION=426x240\n240.m3u8\n"
            + "#EXT-X-STREAM-INF:BANDWIDTH=1400000,RESOLUTION=854x480\n480.m3u8\n"
            + "#EXT-X-STREAM-INF:BANDWIDTH=2500000,RESOLUTION=1280x720\n720.m3u8\n",
            "https://x.example.com/master.m3u8");
        eq("default closest to 360p, tie lower", m2.variants.get(
            Hls.pickDefaultIndex(m2.variants)).height, 240);

        // Only high qualities: default is the lowest.
        Hls.Master m3 = Hls.parseMaster("#EXTM3U\n"
            + "#EXT-X-STREAM-INF:BANDWIDTH=2500000,RESOLUTION=1280x720\n720.m3u8\n"
            + "#EXT-X-STREAM-INF:BANDWIDTH=5000000,RESOLUTION=1920x1080\n1080.m3u8\n",
            "https://x.example.com/master.m3u8");
        eq("default lowest when all high", m3.variants.get(
            Hls.pickDefaultIndex(m3.variants)).height, 720);

        String media = "#EXTM3U\n#EXT-X-TARGETDURATION:10\n"
            + "#EXT-X-MEDIA-SEQUENCE:42\n"
            + "#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\"\n"
            + "#EXTINF:9.5,\nseg42.ts\n"
            + "#EXTINF:10.0,\nseg43.ts\n"
            + "#EXT-X-KEY:METHOD=NONE\n"
            + "#EXTINF:4.2,\nseg44.ts\n"
            + "#EXT-X-ENDLIST\n";
        Hls.Media md = Hls.parseMedia(media, "https://cdn.example.com/v/360/index.m3u8");
        eq("segment count", md.segments.size(), 3);
        eq("sequence starts 42", md.segments.get(0).sequence, 42L);
        eq("sequence increments", md.segments.get(2).sequence, 44L);
        check("duration sum", Math.abs(md.totalDuration - 23.7) < 0.001);
        check("vod not live", !md.isLive());
        eq("key url resolved", md.segments.get(0).keyUrl,
            "https://cdn.example.com/v/360/key.bin");
        check("key none clears", md.segments.get(2).keyUrl == null);

        String live = "#EXTM3U\n#EXT-X-MEDIA-SEQUENCE:7\n#EXTINF:6,\na.ts\n";
        check("live detected", Hls.parseMedia(live, "https://x/l.m3u8").isLive());

        String fmp4 = "#EXTM3U\n#EXT-X-MAP:URI=\"init.mp4\"\n"
            + "#EXTINF:6,\nseg1.m4s\n#EXTINF:6,\nseg2.m4s\n#EXT-X-ENDLIST\n";
        Hls.Media fm = Hls.parseMedia(fmp4, "https://x/v/index.m3u8");
        check("init segment flagged", fm.hasInitSegment);
        eq("map on first segment", fm.segments.get(0).mapUrl,
            "https://x/v/init.mp4");
        check("map not repeated", fm.segments.get(1).mapUrl == null);

        String ranged = "#EXTM3U\n"
            + "#EXT-X-BYTERANGE:1000@0\n#EXTINF:6,\nfile.ts\n"
            + "#EXT-X-BYTERANGE:1000\n#EXTINF:6,\nfile.ts\n"
            + "#EXT-X-ENDLIST\n";
        Hls.Media rm = Hls.parseMedia(ranged, "https://x/v/index.m3u8");
        eq("byterange offset 1", rm.segments.get(0).byteRangeOffset, 0L);
        eq("byterange offset continues", rm.segments.get(1).byteRangeOffset, 1000L);
        eq("byterange length", rm.segments.get(1).byteRangeLength, 1000L);

        byte[] iv = Hls.parseIv("0x0000000000000000000000000000002a");
        check("explicit iv parsed", iv != null && iv[15] == 42);
        check("sequence iv", Hls.ivForSequence(42)[15] == 42
            && Hls.ivForSequence(256)[14] == 1);

        boolean threw = false;
        try {
            Hls.parseMedia("#EXTM3U\n#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"k\"\n"
                + "#EXTINF:6,\na.ts\n", "https://x/i.m3u8");
        } catch (IllegalArgumentException e) { threw = true; }
        check("SAMPLE-AES rejected clearly", threw);

        eq("fmt bytes MB", Fmt.bytes(210L * 1024 * 1024), "210.0 MB");
        eq("fmt duration", Fmt.duration(3725), "1:02:05");
        eq("extract url", MainActivityExtract.extract(
            "ببین https://a.b/c.m3u8?x=1 خوبه"), "https://a.b/c.m3u8?x=1");
    }

    // Mirror of MainActivity.extractUrl logic is Android-bound; test via copy.
    static final class MainActivityExtract {
        static String extract(String text) {
            java.util.regex.Matcher mm =
                java.util.regex.Pattern.compile("https?://\\S+").matcher(text);
            String first = null;
            while (mm.find()) {
                String u = mm.group().replaceAll("[\"'<>)]+$", "");
                if (first == null) first = u;
                if (u.toLowerCase().contains(".m3u8")) return u;
            }
            return first;
        }
    }

    static byte[] encrypt(byte[] plain, byte[] key, byte[] iv) throws Exception {
        Cipher c = Cipher.getInstance("AES/CBC/PKCS5Padding");
        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"),
            new IvParameterSpec(iv));
        return c.doFinal(plain);
    }

    /** In-memory fake CDN: the build VM blocks direct Java TCP, so the
     *  real HttpURLConnection path is exercised on-device, not here. */
    static final class FakeTransport implements Net.Transport {
        final Map<String, byte[]> routes = new HashMap<String, byte[]>();
        final Map<String, String> redirects = new HashMap<String, String>();
        volatile String lastReferer;

        public Net.Response get(String url, Map<String, String> headers,
                                long off, long len) throws java.io.IOException {
            if (headers != null) lastReferer = headers.get("Referer");
            String current = url;
            for (int hop = 0; hop < 8; hop++) {
                String loc = redirects.get(current);
                if (loc == null) break;
                current = Hls.resolve(current, loc);
            }
            byte[] body = routes.get(current);
            if (body == null) throw new java.io.IOException("HTTP 404");
            Net.Response r = new Net.Response();
            r.code = 200;
            r.finalUrl = current;
            if (off >= 0 && len > 0) {
                int from = (int) Math.min(off, body.length);
                int to = (int) Math.min(body.length, off + len);
                r.body = Arrays.copyOfRange(body, from, Math.max(from, to));
            } else {
                r.body = body;
            }
            return r;
        }

        public long contentLength(String url, Map<String, String> headers) {
            byte[] body = routes.get(url);
            return body == null ? -1 : body.length;
        }
    }

    static void httpTests() throws Exception {
        final byte[] key = new byte[16];
        for (int i = 0; i < 16; i++) key[i] = (byte) (i + 1);
        final byte[] plain1 = new byte[5000];
        final byte[] plain2 = new byte[3000];
        Arrays.fill(plain1, (byte) 0x47);
        Arrays.fill(plain2, (byte) 0x48);
        final byte[] enc1 = encrypt(plain1, key, Hls.ivForSequence(10));
        final byte[] enc2 = encrypt(plain2, key, Hls.ivForSequence(11));
        String mediaPlaylist = "#EXTM3U\n#EXT-X-MEDIA-SEQUENCE:10\n"
            + "#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\"\n"
            + "#EXTINF:6,\nseg10.ts\n#EXTINF:6,\nseg11.ts\n#EXT-X-ENDLIST\n";
        String masterPlaylist = "#EXTM3U\n"
            + "#EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360\n"
            + "360/index.m3u8\n";

        FakeTransport fake = new FakeTransport();
        String base = "https://cdn.example.com";
        fake.routes.put(base + "/master.m3u8",
            masterPlaylist.getBytes(StandardCharsets.UTF_8));
        fake.routes.put(base + "/360/index.m3u8",
            mediaPlaylist.getBytes(StandardCharsets.UTF_8));
        fake.routes.put(base + "/360/key.bin", key);
        fake.routes.put(base + "/360/seg10.ts", enc1);
        fake.routes.put(base + "/360/seg11.ts", enc2);
        fake.redirects.put(base + "/redir.m3u8", "/master.m3u8");
        Net.transportOverride = fake;
        try {
            Map<String, String> headers = new HashMap<String, String>();
            headers.put("Referer", "https://site.example/");

            Net.Response r = Net.get(base + "/redir.m3u8", headers);
            check("redirect followed", r.finalUrl.endsWith("/master.m3u8"));
            eq("referer header sent", fake.lastReferer, "https://site.example/");
            Hls.Master m = Hls.parseMaster(
                new String(r.body, StandardCharsets.UTF_8), r.finalUrl);
            eq("master via http", m.variants.size(), 1);

            eq("HEAD content-length", Net.contentLength(
                base + "/360/seg10.ts", headers), (long) enc1.length);

            Downloader dl = new Downloader(headers);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            final int[] lastDone = {0};
            int n = dl.download(m.variants.get(0).url, out, 0, 0,
                new Downloader.Listener() {
                    public void onProgress(int done, int total, long b, long sp) {
                        lastDone[0] = done;
                    }
                });
            eq("downloaded segments", n, 2);
            eq("progress reached total", lastDone[0], 2);
            byte[] got = out.toByteArray();
            eq("decrypted size", got.length, plain1.length + plain2.length);
            check("decrypted content seg1",
                Arrays.equals(Arrays.copyOfRange(got, 0, plain1.length), plain1));
            check("decrypted content seg2", Arrays.equals(
                Arrays.copyOfRange(got, plain1.length, got.length), plain2));

            Downloader dl2 = new Downloader(headers);
            ByteArrayOutputStream out2 = new ByteArrayOutputStream();
            out2.write(plain1);
            int n2 = dl2.download(m.variants.get(0).url, out2, 1,
                plain1.length, null);
            eq("resume segments", n2, 1);
            check("resume content", Arrays.equals(out2.toByteArray(), got));

            Downloader dl3 = new Downloader(headers);
            dl3.cancel();
            boolean cancelled = false;
            try {
                dl3.download(m.variants.get(0).url,
                    new ByteArrayOutputStream(), 0, 0, null);
            } catch (Downloader.Cancelled c) { cancelled = true; }
            check("cancel works", cancelled);

            // Byte-range download through the transport.
            Net.Response ranged = Net.get(base + "/360/seg10.ts", headers, 10, 100);
            eq("range slice length", ranged.body.length, 100);
        } finally {
            Net.transportOverride = null;
        }
    }
}
