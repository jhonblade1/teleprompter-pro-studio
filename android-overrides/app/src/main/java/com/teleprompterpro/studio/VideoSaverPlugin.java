package com.teleprompterpro.studio;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.net.Uri;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.util.Base64;

import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Recibe el video por bloques en un archivo temporal y lo remultiplexa con MediaMuxer
 * a un MP4 estandar con duracion y tabla de fotogramas clave validas para Android y WhatsApp.
 */
@CapacitorPlugin(name = "VideoSaver")
public class VideoSaverPlugin extends Plugin {

    private static class Session {
        String target;
        String fileName;
        File tempRawFile;
        OutputStream tempOut;
        Uri finalUri;
    }

    private final Map<String, Session> sessions = new HashMap<>();

    @PluginMethod
    public void begin(PluginCall call) {
        String fileName = call.getString("fileName");
        String target = call.getString("target", "downloads");

        if (fileName == null || !fileName.matches("[A-Za-z0-9._-]+")) {
            call.reject("Nombre de archivo no valido");
            return;
        }

        // Forzar extension .mp4 en el archivo final
        String mp4Name = fileName.replaceAll("\\.(webm|mp4)$", "") + ".mp4";

        Session s = new Session();
        s.target = target;
        s.fileName = mp4Name;

        try {
            File cacheDir = new File(getContext().getCacheDir(), "raw_recordings");
            if (!cacheDir.exists() && !cacheDir.mkdirs()) {
                throw new IOException("No se pudo crear directorio temporal");
            }
            s.tempRawFile = new File(cacheDir, UUID.randomUUID().toString() + ".raw");
            s.tempOut = new FileOutputStream(s.tempRawFile);

            String id = UUID.randomUUID().toString();
            sessions.put(id, s);

            JSObject result = new JSObject();
            result.put("id", id);
            call.resolve(result);
        } catch (Exception e) {
            discard(s);
            call.reject("No se pudo iniciar la grabacion temporal: " + e.getMessage(), e);
        }
    }

    @PluginMethod
    public void append(PluginCall call) {
        String id = call.getString("id");
        Session s = sessions.get(id);
        String data = call.getString("data");
        if (s == null || data == null) {
            call.reject("Sesion no valida");
            return;
        }
        try {
            s.tempOut.write(Base64.decode(data, Base64.DEFAULT));
            call.resolve();
        } catch (Exception e) {
            sessions.remove(id);
            discard(s);
            call.reject("Error al escribir datos temporales: " + e.getMessage(), e);
        }
    }

    @PluginMethod
    public void finish(PluginCall call) {
        Session s = sessions.remove(call.getString("id"));
        if (s == null) {
            call.reject("Sesion no valida");
            return;
        }

        try {
            s.tempOut.flush();
            s.tempOut.close();
            s.tempOut = null;

            boolean gallery = "gallery".equals(s.target) || "share".equals(s.target);
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, s.fileName);
            values.put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4");
            values.put(MediaStore.MediaColumns.RELATIVE_PATH, gallery
                    ? Environment.DIRECTORY_MOVIES + "/TeleprompterPro"
                    : Environment.DIRECTORY_DOWNLOADS);
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);

            Uri collection = gallery
                    ? MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                    : MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);

            ContentResolver resolver = getContext().getContentResolver();
            s.finalUri = resolver.insert(collection, values);
            if (s.finalUri == null) {
                throw new IOException("Android no permitio crear el archivo MP4");
            }

            boolean remuxed = remuxToStandardMp4(s.tempRawFile, resolver, s.finalUri);
            if (!remuxed) {
                // Respaldo directo si el contenedor ya era compatible
                try (OutputStream out = resolver.openOutputStream(s.finalUri);
                     java.io.FileInputStream in = new java.io.FileInputStream(s.tempRawFile)) {
                    byte[] buf = new byte[65536];
                    int len;
                    while ((len = in.read(buf)) > 0) {
                        out.write(buf, 0, len);
                    }
                }
            }

            ContentValues publishValues = new ContentValues();
            publishValues.put(MediaStore.MediaColumns.IS_PENDING, 0);
            resolver.update(s.finalUri, publishValues, null, null);

            if (s.tempRawFile.exists()) {
                s.tempRawFile.delete();
            }

            if ("share".equals(s.target)) {
                shareUri(s.finalUri);
            }

            JSObject result = new JSObject();
            result.put("fileName", s.fileName);
            call.resolve(result);
        } catch (Exception e) {
            discard(s);
            call.reject("Error al procesar MP4: " + e.getMessage(), e);
        }
    }

    private boolean remuxToStandardMp4(File sourceFile, ContentResolver resolver, Uri destUri) {
        MediaExtractor extractor = new MediaExtractor();
        MediaMuxer muxer = null;
        ParcelFileDescriptor pfd = null;
        try {
            extractor.setDataSource(sourceFile.getAbsolutePath());
            int trackCount = extractor.getTrackCount();
            if (trackCount == 0) return false;

            pfd = resolver.openFileDescriptor(destUri, "rw");
            if (pfd == null) return false;

            muxer = new MediaMuxer(pfd.getFileDescriptor(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);

            Map<Integer, Integer> trackIndexMap = new HashMap<>();
            int maxBufferSize = 1024 * 1024;

            for (int i = 0; i < trackCount; i++) {
                MediaFormat format = extractor.getTrackFormat(i);
                String mime = format.getString(MediaFormat.KEY_MIME);
                if (mime != null && (mime.startsWith("video/avc") || mime.startsWith("audio/mp4a"))) {
                    extractor.selectTrack(i);
                    int dstIndex = muxer.addTrack(format);
                    trackIndexMap.put(i, dstIndex);
                    if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                        maxBufferSize = Math.max(maxBufferSize, format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE));
                    }
                }
            }

            if (trackIndexMap.isEmpty()) {
                return false;
            }

            muxer.start();
            ByteBuffer buffer = ByteBuffer.allocate(maxBufferSize);
            MediaCodec.BufferInfo bufferInfo = new MediaCodec.BufferInfo();

            long startPtsUs = -1;

            while (true) {
                int sampleSize = extractor.readSampleData(buffer, 0);
                if (sampleSize < 0) {
                    break;
                }
                int srcTrack = extractor.getSampleTrackIndex();
                Integer dstTrack = trackIndexMap.get(srcTrack);
                if (dstTrack != null) {
                    long pts = extractor.getSampleTime();
                    if (startPtsUs < 0) {
                        startPtsUs = pts;
                    }
                    bufferInfo.offset = 0;
                    bufferInfo.size = sampleSize;
                    bufferInfo.presentationTimeUs = Math.max(0, pts - startPtsUs);
                    int flags = extractor.getSampleFlags();
                    int codecFlags = 0;
                    if ((flags & MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
                        codecFlags |= MediaCodec.BUFFER_FLAG_KEY_FRAME;
                    }
                    bufferInfo.flags = codecFlags;
                    muxer.writeSampleData(dstTrack, buffer, bufferInfo);
                }
                extractor.advance();
            }

            muxer.stop();
            return true;
        } catch (Exception e) {
            return false;
        } finally {
            try { extractor.release(); } catch (Exception ignored) {}
            try { if (muxer != null) muxer.release(); } catch (Exception ignored) {}
            try { if (pfd != null) pfd.close(); } catch (Exception ignored) {}
        }
    }

    @PluginMethod
    public void abort(PluginCall call) {
        Session s = sessions.remove(call.getString("id"));
        if (s != null) {
            discard(s);
        }
        call.resolve();
    }

    private void shareUri(Uri uri) {
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType("video/mp4");
        send.putExtra(Intent.EXTRA_STREAM, uri);
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        getActivity().startActivity(Intent.createChooser(send, "Compartir video"));
    }

    private void discard(Session s) {
        try {
            if (s.tempOut != null) s.tempOut.close();
        } catch (IOException ignored) {}
        if (s.tempRawFile != null && s.tempRawFile.exists()) {
            s.tempRawFile.delete();
        }
        if (s.finalUri != null) {
            getContext().getContentResolver().delete(s.finalUri, null, null);
        }
    }
}
