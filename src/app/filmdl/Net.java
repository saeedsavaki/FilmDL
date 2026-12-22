package app.filmdl;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.zip.GZIPInputStream;

/** Small HTTP helper: redirects (incl. http&lt;-&gt;https), gzip, custom headers. */
public final class Net {
    private Net() {}

    /** Test seam: when set, all requests go through it (JVM tests only). */
    public interface Transport {
        Response get(String url, Map<String, String> headers,
                     long rangeOffset, long rangeLength) throws IOException;
        long contentLength(String url, Map<String, String> headers);
    }

    public static volatile Transport transportOverride;

    public static final String USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) "
        + "Chrome/126.0 Mobile Safari/537.36 FilmDL/0.1";

    public static final class Response {
        public int code;
        public String finalUrl;
        public byte[] body;
        public String contentType = "";
    }

    public static Response get(String url, Map<String, String> headers,
                               long rangeOffset, long rangeLength) throws IOException {
        Transport t = transportOverride;
        if (t != null) return t.get(url, headers, rangeOffset, rangeLength);
        String current = url;
        for (int hop = 0; hop < 8; hop++) {
            HttpURLConnection c = (HttpURLConnection) new URL(current).openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(15000);
            c.setReadTimeout(30000);
            c.setRequestProperty("User-Agent", USER_AGENT);
            c.setRequestProperty("Accept-Encoding", "gzip");
            if (headers != null) {
                for (Map.Entry<String, String> e : headers.entrySet()) {
                    if (e.getValue() != null && e.getValue().length() > 0) {
                        c.setRequestProperty(e.getKey(), e.getValue());
                    }
                }
            }
            if (rangeOffset >= 0 && rangeLength > 0) {
                c.setRequestProperty("Range",
                    "bytes=" + rangeOffset + "-" + (rangeOffset + rangeLength - 1));
            }
            int code = c.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String loc = c.getHeaderField("Location");
                c.disconnect();
                if (loc == null) throw new IOException("ریدایرکت بدون آدرس (HTTP " + code + ")");
                current = Hls.resolve(current, loc);
                continue;
            }
            Response r = new Response();
            r.code = code;
            r.finalUrl = current;
            String ct = c.getContentType();
            r.contentType = ct == null ? "" : ct;
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            if (in == null) {
                r.body = new byte[0];
                return r;
            }
            String enc = c.getContentEncoding();
            if (enc != null && enc.toLowerCase().contains("gzip")) {
                in = new GZIPInputStream(in);
            }
            r.body = readAll(in);
            in.close();
            if (code >= 400) {
                throw new IOException("HTTP " + code + " برای " + hostOf(current));
            }
            if (rangeOffset >= 0 && rangeLength > 0 && code == 200
                    && r.body.length > rangeLength) {
                // Server ignored Range: slice locally.
                byte[] slice = new byte[(int) rangeLength];
                System.arraycopy(r.body, (int) Math.min(rangeOffset, r.body.length),
                    slice, 0, (int) Math.min(rangeLength,
                        Math.max(0, r.body.length - rangeOffset)));
                r.body = slice;
            }
            return r;
        }
        throw new IOException("ریدایرکت بیش از حد");
    }

    public static Response get(String url, Map<String, String> headers) throws IOException {
        return get(url, headers, -1, -1);
    }

    public static String getText(String url, Map<String, String> headers) throws IOException {
        Response r = get(url, headers);
        return new String(r.body, StandardCharsets.UTF_8);
    }


    /** Content-Length via HEAD, or -1 when the server does not provide it. */
    public static long contentLength(String url, Map<String, String> headers) {
        Transport t = transportOverride;
        if (t != null) return t.contentLength(url, headers);
        String current = url;
        for (int hop = 0; hop < 8; hop++) {
            try {
                HttpURLConnection c = (HttpURLConnection)
                    new URL(current).openConnection();
                c.setInstanceFollowRedirects(false);
                c.setConnectTimeout(10000);
                c.setReadTimeout(15000);
                c.setRequestMethod("HEAD");
                c.setRequestProperty("User-Agent", USER_AGENT);
                if (headers != null) {
                    for (Map.Entry<String, String> e : headers.entrySet()) {
                        if (e.getValue() != null && e.getValue().length() > 0) {
                            c.setRequestProperty(e.getKey(), e.getValue());
                        }
                    }
                }
                int code = c.getResponseCode();
                if (code == 301 || code == 302 || code == 303
                        || code == 307 || code == 308) {
                    String loc = c.getHeaderField("Location");
                    c.disconnect();
                    if (loc == null) return -1;
                    current = Hls.resolve(current, loc);
                    continue;
                }
                long len = c.getContentLengthLong();
                c.disconnect();
                return code >= 400 ? -1 : len;
            } catch (Exception e) {
                return -1;
            }
        }
        return -1;
    }

    static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[64 * 1024];
        int n;
        while ((n = in.read(buf)) >= 0) {
            if (n > 0) out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    static String hostOf(String url) {
        try { return new URL(url).getHost(); } catch (Exception e) { return url; }
    }
}
