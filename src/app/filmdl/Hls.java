package app.filmdl;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Minimal, dependency-free HLS (m3u8) parser. Pure Java: unit-testable on the JVM. */
public final class Hls {
    private Hls() {}

    public static final class Variant {
        public String url;
        public long bandwidth;
        public long averageBandwidth;
        public int width;
        public int height;
        public String codecs = "";
        public String audioGroup = "";
        public String name = "";

        public String qualityLabel() {
            if (height > 0) return height + "p";
            if (width > 0) return width + "x?";
            return "کیفیت نامشخص";
        }

        public long effectiveBandwidth() {
            return averageBandwidth > 0 ? averageBandwidth : bandwidth;
        }

        /** Estimated bytes for the given duration, or -1 when unknown. */
        public long estimatedBytes(double durationSeconds) {
            long bw = effectiveBandwidth();
            if (bw <= 0 || durationSeconds <= 0) return -1;
            return (long) (bw / 8.0 * durationSeconds);
        }
    }

    public static final class AudioRendition {
        public String groupId = "";
        public String name = "";
        public String language = "";
        public String url = "";
        public boolean isDefault;
    }

    public static final class Segment {
        public String url;
        public double duration;
        public long sequence;
        public long byteRangeOffset = -1;
        public long byteRangeLength = -1;
        public String keyUrl;      // null = not encrypted
        public byte[] keyIv;       // null = derive from sequence number
        public String mapUrl;      // init segment to write before this segment, or null
        public long mapByteRangeOffset = -1;
        public long mapByteRangeLength = -1;
    }

    public static final class Master {
        public final List<Variant> variants = new ArrayList<Variant>();
        public final List<AudioRendition> audios = new ArrayList<AudioRendition>();

        public AudioRendition audioFor(Variant v) {
            if (v == null || v.audioGroup == null || v.audioGroup.length() == 0) return null;
            AudioRendition first = null;
            for (AudioRendition a : audios) {
                if (!v.audioGroup.equals(a.groupId) || a.url.length() == 0) continue;
                if (a.isDefault) return a;
                if (first == null) first = a;
            }
            return first;
        }
    }

    public static final class Media {
        public final List<Segment> segments = new ArrayList<Segment>();
        public boolean endList;
        public long mediaSequence;
        public double totalDuration;
        public boolean hasInitSegment;

        public boolean isLive() { return !endList; }
    }

    public static boolean isMaster(String text) {
        return text != null && text.contains("#EXT-X-STREAM-INF");
    }

    public static boolean looksLikePlaylist(String text) {
        return text != null && text.trim().startsWith("#EXTM3U");
    }

    static String resolve(String base, String ref) {
        if (ref == null) return null;
        ref = ref.trim();
        try {
            return new URI(base).resolve(ref).toString();
        } catch (Exception e) {
            return ref;
        }
    }

    /** Parse an attribute list like BANDWIDTH=123,CODECS="avc1.4d,mp4a.40",RESOLUTION=640x360 */
    static Map<String, String> parseAttrs(String s) {
        Map<String, String> out = new LinkedHashMap<String, String>();
        int i = 0, n = s.length();
        while (i < n) {
            int eq = s.indexOf('=', i);
            if (eq < 0) break;
            String key = s.substring(i, eq).trim();
            String value;
            if (eq + 1 < n && s.charAt(eq + 1) == '"') {
                int end = s.indexOf('"', eq + 2);
                if (end < 0) end = n;
                value = s.substring(eq + 2, end);
                i = end + 1;
                if (i < n && s.charAt(i) == ',') i++;
            } else {
                int end = s.indexOf(',', eq + 1);
                if (end < 0) end = n;
                value = s.substring(eq + 1, end).trim();
                i = end + 1;
            }
            if (key.length() > 0) out.put(key, value);
        }
        return out;
    }

    private static long parseLong(String s, long def) {
        if (s == null) return def;
        try { return Long.parseLong(s.trim()); } catch (Exception e) { return def; }
    }

    public static Master parseMaster(String text, String baseUrl) {
        Master m = new Master();
        String[] lines = text.split("\\r?\\n");
        Variant pending = null;
        for (String raw : lines) {
            String line = raw.trim();
            if (line.length() == 0) continue;
            if (line.startsWith("#EXT-X-MEDIA:")) {
                Map<String, String> a = parseAttrs(line.substring("#EXT-X-MEDIA:".length()));
                if ("AUDIO".equals(a.get("TYPE"))) {
                    AudioRendition ar = new AudioRendition();
                    ar.groupId = nz(a.get("GROUP-ID"));
                    ar.name = nz(a.get("NAME"));
                    ar.language = nz(a.get("LANGUAGE"));
                    String uri = a.get("URI");
                    ar.url = uri == null ? "" : resolve(baseUrl, uri);
                    ar.isDefault = "YES".equals(a.get("DEFAULT"));
                    m.audios.add(ar);
                }
            } else if (line.startsWith("#EXT-X-STREAM-INF:")) {
                Map<String, String> a = parseAttrs(line.substring("#EXT-X-STREAM-INF:".length()));
                pending = new Variant();
                pending.bandwidth = parseLong(a.get("BANDWIDTH"), 0);
                pending.averageBandwidth = parseLong(a.get("AVERAGE-BANDWIDTH"), 0);
                pending.codecs = nz(a.get("CODECS"));
                pending.audioGroup = nz(a.get("AUDIO"));
                pending.name = nz(a.get("NAME"));
                String res = a.get("RESOLUTION");
                if (res != null) {
                    int x = res.toLowerCase().indexOf('x');
                    if (x > 0) {
                        pending.width = (int) parseLong(res.substring(0, x), 0);
                        pending.height = (int) parseLong(res.substring(x + 1), 0);
                    }
                }
            } else if (!line.startsWith("#")) {
                if (pending != null) {
                    pending.url = resolve(baseUrl, line);
                    m.variants.add(pending);
                    pending = null;
                }
            }
        }
        // Sort ascending by height, then bandwidth: lowest quality first.
        java.util.Collections.sort(m.variants, new java.util.Comparator<Variant>() {
            public int compare(Variant a, Variant b) {
                int ha = a.height > 0 ? a.height : Integer.MAX_VALUE;
                int hb = b.height > 0 ? b.height : Integer.MAX_VALUE;
                if (ha != hb) return ha < hb ? -1 : 1;
                long ba = a.effectiveBandwidth(), bb = b.effectiveBandwidth();
                return ba < bb ? -1 : (ba == bb ? 0 : 1);
            }
        });
        return m;
    }

    public static Media parseMedia(String text, String baseUrl) {
        Media media = new Media();
        String[] lines = text.split("\\r?\\n");
        double pendingDuration = 0;
        long nextByteOffset = -1;
        long pendingRangeLength = -1;
        long pendingRangeOffset = -1;
        String keyUrl = null;
        byte[] keyIv = null;
        String mapUrl = null;
        long mapRangeOffset = -1, mapRangeLength = -1;
        boolean mapPending = false;
        long sequence = 0;
        boolean sequenceSet = false;

        for (String raw : lines) {
            String line = raw.trim();
            if (line.length() == 0) continue;
            if (line.startsWith("#EXT-X-MEDIA-SEQUENCE:")) {
                sequence = parseLong(line.substring("#EXT-X-MEDIA-SEQUENCE:".length()), 0);
                media.mediaSequence = sequence;
                sequenceSet = true;
            } else if (line.startsWith("#EXT-X-ENDLIST")) {
                media.endList = true;
            } else if (line.startsWith("#EXT-X-KEY:")) {
                Map<String, String> a = parseAttrs(line.substring("#EXT-X-KEY:".length()));
                String method = nz(a.get("METHOD"));
                if ("NONE".equals(method)) {
                    keyUrl = null; keyIv = null;
                } else if ("AES-128".equals(method)) {
                    keyUrl = resolve(baseUrl, a.get("URI"));
                    keyIv = parseIv(a.get("IV"));
                } else {
                    throw new IllegalArgumentException(
                        "رمزنگاری این استریم (" + method + ") پشتیبانی نمی‌شود.");
                }
            } else if (line.startsWith("#EXT-X-MAP:")) {
                Map<String, String> a = parseAttrs(line.substring("#EXT-X-MAP:".length()));
                mapUrl = resolve(baseUrl, a.get("URI"));
                long[] r = parseByteRange(a.get("BYTERANGE"), -1);
                mapRangeLength = r[0]; mapRangeOffset = r[1];
                mapPending = true;
                media.hasInitSegment = true;
            } else if (line.startsWith("#EXT-X-BYTERANGE:")) {
                long[] r = parseByteRange(
                    line.substring("#EXT-X-BYTERANGE:".length()).trim(), nextByteOffset);
                pendingRangeLength = r[0];
                pendingRangeOffset = r[1];
            } else if (line.startsWith("#EXTINF:")) {
                String v = line.substring("#EXTINF:".length());
                int comma = v.indexOf(',');
                if (comma >= 0) v = v.substring(0, comma);
                try { pendingDuration = Double.parseDouble(v.trim()); }
                catch (Exception e) { pendingDuration = 0; }
            } else if (!line.startsWith("#")) {
                Segment s = new Segment();
                s.url = resolve(baseUrl, line);
                s.duration = pendingDuration;
                s.sequence = sequence;
                s.keyUrl = keyUrl;
                s.keyIv = keyIv;
                if (pendingRangeLength >= 0) {
                    s.byteRangeLength = pendingRangeLength;
                    s.byteRangeOffset = pendingRangeOffset >= 0 ? pendingRangeOffset : 0;
                    nextByteOffset = s.byteRangeOffset + s.byteRangeLength;
                }
                if (mapPending) {
                    s.mapUrl = mapUrl;
                    s.mapByteRangeOffset = mapRangeOffset;
                    s.mapByteRangeLength = mapRangeLength;
                    mapPending = false;
                }
                media.segments.add(s);
                media.totalDuration += pendingDuration;
                pendingDuration = 0;
                pendingRangeLength = -1;
                pendingRangeOffset = -1;
                sequence++;
            }
        }
        if (!sequenceSet) media.mediaSequence = 0;
        return media;
    }

    /** Returns {length, offset}; offset -1 when absent and no fallback. */
    static long[] parseByteRange(String v, long fallbackOffset) {
        if (v == null) return new long[]{-1, -1};
        v = v.trim().replace("\"", "");
        int at = v.indexOf('@');
        if (at >= 0) {
            return new long[]{parseLong(v.substring(0, at), -1),
                              parseLong(v.substring(at + 1), -1)};
        }
        return new long[]{parseLong(v, -1), fallbackOffset};
    }

    static byte[] parseIv(String iv) {
        if (iv == null) return null;
        String h = iv.trim();
        if (h.startsWith("0x") || h.startsWith("0X")) h = h.substring(2);
        if (h.length() == 0) return null;
        if (h.length() % 2 == 1) h = "0" + h;
        byte[] out = new byte[16];
        int bytes = Math.min(16, h.length() / 2);
        for (int i = 0; i < bytes; i++) {
            int hi = Character.digit(h.charAt(h.length() - 2 * (i + 1)), 16);
            int lo = Character.digit(h.charAt(h.length() - 2 * i - 1), 16);
            if (hi < 0 || lo < 0) return null;
            out[15 - i] = (byte) ((hi << 4) | lo);
        }
        return out;
    }

    /** IV derived from the media sequence number (HLS spec, big-endian 128-bit). */
    public static byte[] ivForSequence(long sequence) {
        byte[] iv = new byte[16];
        for (int i = 0; i < 8; i++) {
            iv[15 - i] = (byte) (sequence >>> (8 * i));
        }
        return iv;
    }

    /**
     * Default choice for a fast download: the quality closest to 360p
     * without going above 480p (ties go to the lower one), otherwise the
     * lowest available. Variants must be sorted ascending.
     */
    public static int pickDefaultIndex(List<Variant> variants) {
        if (variants == null || variants.isEmpty()) return -1;
        int best = -1;
        int bestDiff = Integer.MAX_VALUE;
        for (int i = 0; i < variants.size(); i++) {
            int h = variants.get(i).height;
            if (h <= 0 || h > 480) continue;
            int diff = Math.abs(h - 360);
            if (diff < bestDiff) {
                bestDiff = diff;
                best = i;
            }
        }
        return best >= 0 ? best : 0;
    }

    private static String nz(String s) { return s == null ? "" : s; }
}
