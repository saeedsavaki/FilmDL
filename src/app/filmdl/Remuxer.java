package app.filmdl;

import android.content.Context;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import java.io.IOException;
import java.nio.ByteBuffer;

/**
 * Best-effort lossless remux of a downloaded .ts (plus optional separate
 * audio .ts) into .mp4 with the platform extractor/muxer. Any failure
 * returns null and the caller keeps the original .ts.
 */
public final class Remuxer {
    private Remuxer() {}

    public interface SinkFactory {
        Uri create(String name, String mime) throws IOException;
        void delete(Uri u);
    }

    private static final class Source {
        MediaExtractor extractor;
        int trackIndex;
        int muxerTrack = -1;
        ByteBuffer buffer = ByteBuffer.allocate(1024 * 1024);
        android.media.MediaCodec.BufferInfo info =
            new android.media.MediaCodec.BufferInfo();
        boolean done;
    }

    public static Uri tryRemux(Context ctx, Uri videoUri, Uri audioUri,
                               String mp4Name, SinkFactory sink) {
        Uri outUri = null;
        ParcelFileDescriptor pfd = null;
        MediaMuxer muxer = null;
        Source video = null, audio = null, muxedAudio = null;
        try {
            video = openTrack(ctx, videoUri, "video/");
            if (video == null) return null;
            if (audioUri != null) {
                audio = openTrack(ctx, audioUri, "audio/");
            } else {
                muxedAudio = openTrack(ctx, videoUri, "audio/");
            }
            Source audioSrc = audio != null ? audio : muxedAudio;

            outUri = sink.create(mp4Name, "video/mp4");
            pfd = ctx.getContentResolver().openFileDescriptor(outUri, "w");
            if (pfd == null) throw new IOException("no fd");
            muxer = new MediaMuxer(pfd.getFileDescriptor(),
                MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);

            video.muxerTrack = muxer.addTrack(
                video.extractor.getTrackFormat(video.trackIndex));
            if (audioSrc != null) {
                try {
                    audioSrc.muxerTrack = muxer.addTrack(
                        audioSrc.extractor.getTrackFormat(audioSrc.trackIndex));
                } catch (Exception e) {
                    audioSrc = null; // e.g. AC3: ship video-only mp4 is wrong; bail
                    throw e;
                }
            }
            muxer.start();

            Source[] sources = audioSrc != null
                ? new Source[]{video, audioSrc} : new Source[]{video};
            boolean anyLeft = true;
            while (anyLeft) {
                anyLeft = false;
                // Write the source whose next sample has the smallest timestamp.
                Source next = null;
                for (Source s : sources) {
                    if (s.done) continue;
                    anyLeft = true;
                    if (next == null || s.extractor.getSampleTime()
                            < next.extractor.getSampleTime()) {
                        next = s;
                    }
                }
                if (next == null) break;
                int size = next.extractor.readSampleData(next.buffer, 0);
                if (size < 0) {
                    next.done = true;
                    continue;
                }
                next.info.offset = 0;
                next.info.size = size;
                next.info.presentationTimeUs = Math.max(0,
                    next.extractor.getSampleTime());
                next.info.flags = (next.extractor.getSampleFlags()
                    & MediaExtractor.SAMPLE_FLAG_SYNC) != 0
                    ? android.media.MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
                muxer.writeSampleData(next.muxerTrack, next.buffer, next.info);
                if (!next.extractor.advance()) next.done = true;
            }
            muxer.stop();
            muxer.release();
            muxer = null;
            pfd.close();
            pfd = null;
            return outUri;
        } catch (Exception e) {
            if (muxer != null) {
                try { muxer.release(); } catch (Exception ignored) {}
            }
            if (pfd != null) {
                try { pfd.close(); } catch (Exception ignored) {}
            }
            if (outUri != null) sink.delete(outUri);
            return null;
        } finally {
            close(video);
            close(audio);
            close(muxedAudio);
        }
    }

    private static Source openTrack(Context ctx, Uri uri, String mimePrefix) {
        MediaExtractor ex = new MediaExtractor();
        try {
            ex.setDataSource(ctx, uri, null);
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat f = ex.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith(mimePrefix)) {
                    ex.selectTrack(i);
                    Source s = new Source();
                    s.extractor = ex;
                    s.trackIndex = i;
                    return s;
                }
            }
            ex.release();
            return null;
        } catch (Exception e) {
            try { ex.release(); } catch (Exception ignored) {}
            return null;
        }
    }

    private static void close(Source s) {
        if (s != null && s.extractor != null) {
            try { s.extractor.release(); } catch (Exception ignored) {}
        }
    }
}
