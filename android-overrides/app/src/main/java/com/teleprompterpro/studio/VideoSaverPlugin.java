package com.teleprompterpro.studio;

import android.content.ClipData;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Base64;

import androidx.core.content.FileProvider;

import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Guarda el video recibido por bloques (base64) para no cargar todo el archivo en el puente.
 * Destinos: "downloads" (Descargas), "gallery" (Movies/TeleprompterPro) y "share".
 * Requiere minSdk 29 (Android 10).
 */
@CapacitorPlugin(name = "VideoSaver")
public class VideoSaverPlugin extends Plugin {

    private static final long ONE_DAY_MS = 24L * 60 * 60 * 1000;

    private static class Session {
        String target;
        String mimeType;
        String fileName;
        Uri uri;
        File file;
        OutputStream out;
    }

    private final Map<String, Session> sessions = new HashMap<>();

    @PluginMethod
    public void begin(PluginCall call) {
        String fileName = call.getString("fileName");
        String mimeType = call.getString("mimeType", "video/mp4");
        String target = call.getString("target", "downloads");

        if (fileName == null || !fileName.matches("[A-Za-z0-9._-]+")) {
            call.reject("Nombre de archivo no válido");
            return;
        }

        Session s = new Session();
        s.target = target;
        s.mimeType = mimeType;
        s.fileName = fileName;

        try {
            if ("share".equals(target)) {
                File dir = new File(getContext().getCacheDir(), "shared_videos");
                if (!dir.exists() && !dir.mkdirs()) {
                    throw new IOException("No se pudo crear la carpeta temporal");
                }
                deleteOldFiles(dir);
                s.file = new File(dir, fileName);
                s.out = new FileOutputStream(s.file);
            } else {
                boolean gallery = "gallery".equals(target);
                ContentValues values = new ContentValues();
                values.put(MediaStore.MediaColumns.DISPLAY_NAME, fileName);
                values.put(MediaStore.MediaColumns.MIME_TYPE, mimeType);
                values.put(MediaStore.MediaColumns.RELATIVE_PATH, gallery
                        ? Environment.DIRECTORY_MOVIES + "/TeleprompterPro"
                        : Environment.DIRECTORY_DOWNLOADS);
                values.put(MediaStore.MediaColumns.IS_PENDING, 1);

                Uri collection = gallery
                        ? MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                        : MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);

                ContentResolver resolver = getContext().getContentResolver();
                s.uri = resolver.insert(collection, values);
                if (s.uri == null) {
                    throw new IOException("Android no permitió crear el archivo");
                }
                s.out = resolver.openOutputStream(s.uri);
                if (s.out == null) {
                    throw new IOException("No se pudo abrir el archivo");
                }
            }

            String id = UUID.randomUUID().toString();
            sessions.put(id, s);
            JSObject result = new JSObject();
            result.put("id", id);
            call.resolve(result);
        } catch (Exception e) {
            discard(s);
            call.reject("No se pudo iniciar el guardado: " + e.getMessage(), e);
        }
    }

    @PluginMethod
    public void append(PluginCall call) {
        String id = call.getString("id");
        Session s = sessions.get(id);
        String data = call.getString("data");
        if (s == null || data == null) {
            call.reject("Sesión de guardado no válida");
            return;
        }
        try {
            s.out.write(Base64.decode(data, Base64.DEFAULT));
            call.resolve();
        } catch (Exception e) {
            sessions.remove(id);
            discard(s);
            call.reject("Error al escribir (¿almacenamiento lleno?): " + e.getMessage(), e);
        }
    }

    @PluginMethod
    public void finish(PluginCall call) {
        Session s = sessions.remove(call.getString("id"));
        if (s == null) {
            call.reject("Sesión de guardado no válida");
            return;
        }
        try {
            s.out.flush();
            s.out.close();

            if ("share".equals(s.target)) {
                share(s);
            } else {
                // Publica el archivo para que sea visible en Archivos y en Galería.
                ContentValues values = new ContentValues();
                values.put(MediaStore.MediaColumns.IS_PENDING, 0);
                getContext().getContentResolver().update(s.uri, values, null, null);
            }

            JSObject result = new JSObject();
            result.put("fileName", s.fileName);
            call.resolve(result);
        } catch (Exception e) {
            discard(s);
            call.reject("No se pudo completar el guardado: " + e.getMessage(), e);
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

    private void share(Session s) {
        Uri uri = FileProvider.getUriForFile(
                getContext(), getContext().getPackageName() + ".fileprovider", s.file);

        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType(s.mimeType);
        send.putExtra(Intent.EXTRA_STREAM, uri);
        send.setClipData(ClipData.newRawUri(s.fileName, uri));
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);

        getActivity().startActivity(Intent.createChooser(send, "Compartir video"));
    }

    private void discard(Session s) {
        try {
            if (s.out != null) {
                s.out.close();
            }
        } catch (IOException ignored) {
            // El archivo se elimina a continuación.
        }
        if (s.uri != null) {
            getContext().getContentResolver().delete(s.uri, null, null);
        }
        if (s.file != null && s.file.exists()) {
            s.file.delete();
        }
    }

    private void deleteOldFiles(File dir) {
        File[] files = dir.listFiles();
        if (files == null) {
            return;
        }
        long limit = System.currentTimeMillis() - ONE_DAY_MS;
        for (File f : files) {
            if (f.lastModified() < limit) {
                f.delete();
            }
        }
    }
}
