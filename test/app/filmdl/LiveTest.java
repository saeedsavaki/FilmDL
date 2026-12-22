package app.filmdl;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Manual live test against a real public HLS stream, using the exact same
 * parser / quality-picker / downloader code as the app. The build VM blocks
 * direct Java TCP, so HTTP goes through curl subprocesses; on the phone the
 * same code uses HttpURLConnection.
 *
 * Usage: LiveTest <master.m3u8 url> <output.ts>
 */
public class LiveTest {

    static final class CurlTransport implements Net.Transport {
        public Net.Response get(String url, Map<String, String> headers,
                                long off, long len) throws IOException {
            File tmp = File.createTempFile("filmdl-", ".bin");
            try {
                List<String> cmd = new ArrayList<String>();
                cmd.add("curl");
                cmd.add("-sL");
                cmd.add("--max-time");
                cmd.add("60");
                cmd.add("-A");
                cmd.add(Net.USER_AGENT);
                if (headers != null) {
                    for (Map.Entry<String, String> e : headers.entrySet()) {
                        cmd.add("-H");
                        cmd.add(e.getKey() + ": " + e.getValue());
                    }
                }
                if (off >= 0 && len > 0) {
                    cmd.add("-r");
                    cmd.add(off + "-" + (off + len - 1));
                }
                cmd.add("-o");
                cmd.add(tmp.getAbsolutePath());
                cmd.add("-w");
                cmd.add("%{url_effective} %{http_code}");
                cmd.add(url);
                Process p = new ProcessBuilder(cmd).start();
                String meta = new String(readAll(p), StandardCharsets.UTF_8).trim();
                int exit = p.waitFor();
                if (exit != 0) throw new IOException("curl exit " + exit);
                int sp = meta.lastIndexOf(' ');
                Net.Response r = new Net.Response();
                r.finalUrl = meta.substring(0, sp);
                r.code = Integer.parseInt(meta.substring(sp + 1));
                if (r.code >= 400) throw new IOException("HTTP " + r.code);
                r.body = Files.readAllBytes(tmp.toPath());
                return r;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException(e);
            } finally {
                tmp.delete();
            }
        }

        public long contentLength(String url, Map<String, String> headers) {
            try {
                Process p = new ProcessBuilder("curl", "-sIL", "--max-time", "30",
                    "-A", Net.USER_AGENT, url).start();
                String out = new String(readAll(p), StandardCharsets.UTF_8);
                p.waitFor();
                long len = -1;
                for (String line : out.split("\\r?\\n")) {
                    if (line.toLowerCase().startsWith("content-length:")) {
                        len = Long.parseLong(line.substring(15).trim());
                    }
                }
                return len;
            } catch (Exception e) {
                return -1;
            }
        }

        private byte[] readAll(Process p) throws IOException {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            java.io.InputStream in = p.getInputStream();
            while ((n = in.read(buf)) >= 0) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }

    public static void main(String[] args) throws Exception {
        String masterUrl = args[0];
        String outputPath = args[1];
        Net.transportOverride = new CurlTransport();
        Map<String, String> headers = new HashMap<String, String>();

        Net.Response r = Net.get(masterUrl, headers);
        String text = new String(r.body, StandardCharsets.UTF_8);
        Hls.Master master = Hls.parseMaster(text, r.finalUrl);
        System.out.println("کیفیت‌ها (حجم کنار هر کیفیت):");
        double duration = 0;
        for (Hls.Variant v : master.variants) {
            String mt = Net.getText(v.url, headers);
            Hls.Media media = Hls.parseMedia(mt, v.url);
            duration = media.totalDuration;
            long est = v.estimatedBytes(media.totalDuration);
            System.out.println("  " + v.qualityLabel() + " (" + v.width + "x"
                + v.height + ") • " + (v.effectiveBandwidth() / 1000)
                + " kbps • حجم حدود " + Fmt.bytes(est)
                + " • " + media.segments.size() + " سگمنت");
        }
        System.out.println("مدت فیلم: " + Fmt.duration(duration));

        int def = Hls.pickDefaultIndex(master.variants);
        Hls.Variant chosen = master.variants.get(def);
        long estimate = chosen.estimatedBytes(duration);
        System.out.println("انتخاب پیش‌فرض اپ: " + chosen.qualityLabel()
            + " • حجم حدود " + Fmt.bytes(estimate));

        Downloader dl = new Downloader(headers);
        FileOutputStream out = new FileOutputStream(outputPath);
        long started = System.currentTimeMillis();
        int segments = dl.download(chosen.url, out, 0, 0,
            new Downloader.Listener() {
                public void onProgress(int done, int total, long bytes, long speed) {
                    if (done == total || done % 10 == 0) {
                        System.out.println("  سگمنت " + done + "/" + total
                            + " • " + Fmt.bytes(bytes)
                            + (speed > 0 ? " • " + Fmt.speed(speed) : ""));
                    }
                }
            });
        out.close();
        long elapsed = System.currentTimeMillis() - started;
        File f = new File(outputPath);
        System.out.println("تمام شد: " + segments + " سگمنت، حجم واقعی "
            + Fmt.bytes(f.length()) + " (" + f.length() + " بایت)"
            + "، برآورد " + Fmt.bytes(estimate)
            + "، زمان " + (elapsed / 1000.0) + " ثانیه");

        // TS sync-byte sanity: 0x47 every 188 bytes.
        byte[] head = Files.readAllBytes(f.toPath());
        int packets = Math.min(100, head.length / 188);
        int synced = 0;
        for (int i = 0; i < packets; i++) {
            if (head[i * 188] == 0x47) synced++;
        }
        System.out.println("چک TS: " + synced + "/" + packets
            + " پکت با بایت سینک 0x47");
        if (synced != packets) System.exit(2);
    }
}
