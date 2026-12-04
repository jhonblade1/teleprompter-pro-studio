package com.teleprompterpro.studio;

import android.Manifest;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.RectF;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CameraMetadata;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.MediaRecorder;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.HandlerThread;
import android.provider.MediaStore;
import android.util.Size;
import android.view.Surface;
import android.view.TextureView;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;

import com.getcapacitor.JSObject;
import com.getcapacitor.PermissionState;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.getcapacitor.annotation.Permission;
import com.getcapacitor.annotation.PermissionCallback;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;

@CapacitorPlugin(
    name = "NativeCamera",
    permissions = {
        @Permission(strings = { Manifest.permission.CAMERA }, alias = "camera"),
        @Permission(strings = { Manifest.permission.RECORD_AUDIO }, alias = "microphone")
    }
)
public class NativeCameraPlugin extends Plugin {

    private TextureView textureView;
    private CameraDevice cameraDevice;
    private CameraCaptureSession captureSession;
    private CaptureRequest.Builder previewRequestBuilder;
    private MediaRecorder mediaRecorder;

    private HandlerThread backgroundThread;
    private Handler backgroundHandler;

    private String cameraId;
    private boolean isFrontCamera = true;
    private boolean isRecording = false;
    private Size videoSize = new Size(1280, 720);
    private Size previewSize = new Size(1280, 720);
    private int sensorOrientation = 270;

    private File currentVideoFile;
    private String currentFileName;

    @Override
    public void load() {
        getActivity().runOnUiThread(() -> {
            ViewGroup parent = (ViewGroup) getBridge().getWebView().getParent();
            if (parent != null && textureView == null) {
                textureView = new TextureView(getContext());
                FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                );
                // Insertar detras del WebView (indice 0)
                parent.addView(textureView, 0, params);
                getBridge().getWebView().setBackgroundColor(Color.TRANSPARENT);
            }
        });
    }

    private void startBackgroundThread() {
        if (backgroundThread != null) return;
        backgroundThread = new HandlerThread("CameraBackground");
        backgroundThread.start();
        backgroundHandler = new Handler(backgroundThread.getLooper());
    }

    private void stopBackgroundThread() {
        if (backgroundThread != null) {
            backgroundThread.quitSafely();
            try {
                backgroundThread.join();
                backgroundThread = null;
                backgroundHandler = null;
            } catch (InterruptedException ignored) {}
        }
    }

    @PluginMethod
    public void startPreview(PluginCall call) {
        Boolean front = call.getBoolean("front", isFrontCamera);
        isFrontCamera = front;

        if (!hasAllPermissions()) {
            requestAllPermissions(call, "permissionsCallback");
            return;
        }
        startBackgroundThread();
        getActivity().runOnUiThread(() -> {
            if (textureView.isAvailable()) {
                openCamera(textureView.getWidth(), textureView.getHeight(), call);
            } else {
                textureView.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
                    @Override
                    public void onSurfaceTextureAvailable(@NonNull SurfaceTexture surface, int width, int height) {
                        openCamera(width, height, call);
                    }
                    @Override
                    public void onSurfaceTextureSizeChanged(@NonNull SurfaceTexture surface, int width, int height) {
                        configureTransform(width, height);
                    }
                    @Override
                    public boolean onSurfaceTextureDestroyed(@NonNull SurfaceTexture surface) {
                        return true;
                    }
                    @Override
                    public void onSurfaceTextureUpdated(@NonNull SurfaceTexture surface) {}
                });
            }
        });
    }

    @PermissionCallback
    private void permissionsCallback(PluginCall call) {
        if (hasAllPermissions()) {
            startBackgroundThread();
            getActivity().runOnUiThread(() -> {
                if (textureView.isAvailable()) {
                    openCamera(textureView.getWidth(), textureView.getHeight(), call);
                } else {
                    call.resolve();
                }
            });
        } else {
            call.reject("Se requieren permisos de camara y microfono.");
        }
    }

    private boolean hasAllPermissions() {
        return getPermissionState("camera") == PermissionState.GRANTED &&
               getPermissionState("microphone") == PermissionState.GRANTED;
    }

    private void openCamera(int width, int height, PluginCall call) {
        closeCameraOnly();
        CameraManager manager = (CameraManager) getContext().getSystemService(Context.CAMERA_SERVICE);
        try {
            int targetLens = isFrontCamera ? CameraCharacteristics.LENS_FACING_FRONT : CameraCharacteristics.LENS_FACING_BACK;
            cameraId = null;
            for (String id : manager.getCameraIdList()) {
                CameraCharacteristics chars = manager.getCameraCharacteristics(id);
                Integer facing = chars.get(CameraCharacteristics.LENS_FACING);
                if (facing != null && facing == targetLens) {
                    cameraId = id;
                    break;
                }
            }
            if (cameraId == null && manager.getCameraIdList().length > 0) {
                cameraId = manager.getCameraIdList()[0];
            }
            if (cameraId == null) {
                if (call != null) call.reject("No se encontro ninguna camara en el dispositivo.");
                return;
            }

            CameraCharacteristics characteristics = manager.getCameraCharacteristics(cameraId);
            sensorOrientation = characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION);
            StreamConfigurationMap map = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            if (map != null) {
                videoSize = chooseVideoSize(map.getOutputSizes(MediaRecorder.class));
                previewSize = videoSize;
            }

            configureTransform(width, height);

            if (ContextCompat.checkSelfPermission(getContext(), Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                if (call != null) call.reject("Permiso de camara denegado.");
                return;
            }

            manager.openCamera(cameraId, new CameraDevice.StateCallback() {
                @Override
                public void onOpened(@NonNull CameraDevice camera) {
                    cameraDevice = camera;
                    startCameraPreviewSession();
                    if (call != null) call.resolve();
                }

                @Override
                public void onDisconnected(@NonNull CameraDevice camera) {
                    camera.close();
                    cameraDevice = null;
                }

                @Override
                public void onError(@NonNull CameraDevice camera, int error) {
                    camera.close();
                    cameraDevice = null;
                    if (call != null) call.reject("Error al abrir camara: " + error);
                }
            }, backgroundHandler);

        } catch (CameraAccessException e) {
            if (call != null) call.reject("Error de acceso a camara: " + e.getMessage());
        }
    }

    private Size chooseVideoSize(Size[] choices) {
        for (Size size : choices) {
            if (size.getWidth() == 1280 && size.getHeight() == 720) {
                return size;
            }
        }
        List<Size> valid = new ArrayList<>();
        for (Size size : choices) {
            if (size.getWidth() <= 1920 && size.getHeight() <= 1080 &&
                size.getWidth() == size.getHeight() * 16 / 9) {
                valid.add(size);
            }
        }
        if (!valid.isEmpty()) {
            return Collections.max(valid, Comparator.comparingInt(s -> s.getWidth() * s.getHeight()));
        }
        return choices[0];
    }

    private void configureTransform(int viewWidth, int viewHeight) {
        if (textureView == null || previewSize == null || viewWidth == 0 || viewHeight == 0) return;
        getActivity().runOnUiThread(() -> {
            int rotation = getActivity().getWindowManager().getDefaultDisplay().getRotation();
            Matrix matrix = new Matrix();
            RectF viewRect = new RectF(0, 0, viewWidth, viewHeight);
            RectF bufferRect = new RectF(0, 0, previewSize.getHeight(), previewSize.getWidth());
            float centerX = viewRect.centerX();
            float centerY = viewRect.centerY();

            if (Surface.ROTATION_90 == rotation || Surface.ROTATION_270 == rotation) {
                bufferRect.offset(centerX - bufferRect.centerX(), centerY - bufferRect.centerY());
                matrix.setRectToRect(viewRect, bufferRect, Matrix.ScaleToFit.FILL);
                float scale = Math.max(
                        (float) viewHeight / previewSize.getHeight(),
                        (float) viewWidth / previewSize.getWidth());
                matrix.postScale(scale, scale, centerX, centerY);
                matrix.postRotate(90 * (rotation - 2), centerX, centerY);
            } else {
                // Center-crop vertical sin deformar
                float scaleX = (float) viewWidth / previewSize.getHeight();
                float scaleY = (float) viewHeight / previewSize.getWidth();
                float scale = Math.max(scaleX, scaleY);
                matrix.setScale(scale / scaleX, scale / scaleY, centerX, centerY);
            }
            textureView.setTransform(matrix);
        });
    }

    private void startCameraPreviewSession() {
        if (cameraDevice == null || !textureView.isAvailable()) return;
        try {
            closePreviewSession();
            SurfaceTexture texture = textureView.getSurfaceTexture();
            texture.setDefaultBufferSize(previewSize.getWidth(), previewSize.getHeight());
            Surface previewSurface = new Surface(texture);

            previewRequestBuilder = cameraDevice.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            previewRequestBuilder.addTarget(previewSurface);

            cameraDevice.createCaptureSession(Collections.singletonList(previewSurface),
                new CameraCaptureSession.StateCallback() {
                    @Override
                    public void onConfigured(@NonNull CameraCaptureSession session) {
                        if (cameraDevice == null) return;
                        captureSession = session;
                        previewRequestBuilder.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO);
                        try {
                            captureSession.setRepeatingRequest(previewRequestBuilder.build(), null, backgroundHandler);
                        } catch (CameraAccessException ignored) {}
                    }
                    @Override
                    public void onConfigureFailed(@NonNull CameraCaptureSession session) {}
                }, backgroundHandler);
        } catch (CameraAccessException ignored) {}
    }

    @PluginMethod
    public void startRecording(PluginCall call) {
        if (cameraDevice == null) {
            call.reject("La camara no esta iniciada.");
            return;
        }
        if (isRecording) {
            call.reject("Ya hay una grabacion en curso.");
            return;
        }

        try {
            closePreviewSession();
            setUpMediaRecorder();

            SurfaceTexture texture = textureView.getSurfaceTexture();
            texture.setDefaultBufferSize(previewSize.getWidth(), previewSize.getHeight());
            Surface previewSurface = new Surface(texture);
            Surface recorderSurface = mediaRecorder.getSurface();

            previewRequestBuilder = cameraDevice.createCaptureRequest(CameraDevice.TEMPLATE_RECORD);
            previewRequestBuilder.addTarget(previewSurface);
            previewRequestBuilder.addTarget(recorderSurface);

            List<Surface> surfaces = Arrays.asList(previewSurface, recorderSurface);

            cameraDevice.createCaptureSession(surfaces, new CameraCaptureSession.StateCallback() {
                @Override
                public void onConfigured(@NonNull CameraCaptureSession session) {
                    captureSession = session;
                    previewRequestBuilder.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO);
                    try {
                        captureSession.setRepeatingRequest(previewRequestBuilder.build(), null, backgroundHandler);
                        mediaRecorder.start();
                        isRecording = true;
                        call.resolve();
                    } catch (Exception e) {
                        call.reject("Error al iniciar grabacion nativa: " + e.getMessage());
                    }
                }

                @Override
                public void onConfigureFailed(@NonNull CameraCaptureSession session) {
                    call.reject("No se pudo configurar la sesion de grabacion.");
                }
            }, backgroundHandler);

        } catch (Exception e) {
            call.reject("Error preparando MediaRecorder: " + e.getMessage());
        }
    }

    private void setUpMediaRecorder() throws IOException {
        if (mediaRecorder != null) {
            mediaRecorder.reset();
        } else {
            mediaRecorder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                    ? new MediaRecorder(getContext())
                    : new MediaRecorder();
        }

        File cacheDir = new File(getContext().getCacheDir(), "recordings");
        if (!cacheDir.exists()) cacheDir.mkdirs();

        String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
        currentFileName = "Teleprompter_" + stamp + ".mp4";
        currentVideoFile = new File(cacheDir, currentFileName);

        mediaRecorder.setAudioSource(MediaRecorder.AudioSource.MIC);
        mediaRecorder.setVideoSource(MediaRecorder.VideoSource.SURFACE);
        mediaRecorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
        mediaRecorder.setOutputFile(currentVideoFile.getAbsolutePath());
        mediaRecorder.setVideoEncodingBitRate(6_000_000);
        mediaRecorder.setVideoFrameRate(30);
        mediaRecorder.setVideoSize(videoSize.getWidth(), videoSize.getHeight());
        mediaRecorder.setVideoEncoder(MediaRecorder.VideoEncoder.H264);
        mediaRecorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
        mediaRecorder.setAudioEncodingBitRate(128_000);
        mediaRecorder.setAudioSamplingRate(44100);

        // Orientacion vertical correcta del video resultante
        int rotation = getActivity().getWindowManager().getDefaultDisplay().getRotation();
        int hint = sensorOrientation;
        if (rotation == Surface.ROTATION_0) {
            hint = sensorOrientation;
        }
        mediaRecorder.setOrientationHint(hint);
        mediaRecorder.prepare();
    }

    @PluginMethod
    public void stopRecording(PluginCall call) {
        if (!isRecording) {
            call.reject("No hay grabacion activa.");
            return;
        }
        isRecording = false;
        try {
            mediaRecorder.stop();
            mediaRecorder.reset();
        } catch (Exception e) {
            call.reject("Error al finalizar archivo MP4: " + e.getMessage());
            startCameraPreviewSession();
            return;
        }

        startCameraPreviewSession();

        JSObject res = new JSObject();
        res.put("fileName", currentFileName);
        res.put("sizeMB", String.format(Locale.US, "%.1f", currentVideoFile.length() / (1024.0 * 1024.0)));
        call.resolve(res);
    }

    @PluginMethod
    public void saveVideo(PluginCall call) {
        String target = call.getString("target", "gallery"); // "downloads", "gallery", "share"
        if (currentVideoFile == null || !currentVideoFile.exists()) {
            call.reject("No hay video grabado disponible.");
            return;
        }

        try {
            if ("share".equals(target)) {
                Uri shareUri = FileProvider.getUriForFile(
                        getContext(),
                        getContext().getPackageName() + ".fileprovider",
                        currentVideoFile
                );
                Intent send = new Intent(Intent.ACTION_SEND);
                send.setType("video/mp4");
                send.putExtra(Intent.EXTRA_STREAM, shareUri);
                send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                getActivity().startActivity(Intent.createChooser(send, "Compartir video"));
                call.resolve();
                return;
            }

            boolean isGallery = "gallery".equals(target);
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, currentFileName);
            values.put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4");
            values.put(MediaStore.MediaColumns.RELATIVE_PATH, isGallery
                    ? Environment.DIRECTORY_MOVIES + "/TeleprompterPro"
                    : Environment.DIRECTORY_DOWNLOADS);
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);

            Uri collection = isGallery
                    ? MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                    : MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);

            ContentResolver resolver = getContext().getContentResolver();
            Uri destUri = resolver.insert(collection, values);
            if (destUri == null) {
                throw new IOException("No se pudo crear entrada en MediaStore");
            }

            try (OutputStream out = resolver.openOutputStream(destUri);
                 FileInputStream in = new FileInputStream(currentVideoFile)) {
                byte[] buffer = new byte[65536];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    out.write(buffer, 0, read);
                }
            }

            ContentValues publish = new ContentValues();
            publish.put(MediaStore.MediaColumns.IS_PENDING, 0);
            resolver.update(destUri, publish, null, null);

            JSObject res = new JSObject();
            res.put("fileName", currentFileName);
            call.resolve(res);
        } catch (Exception e) {
            call.reject("Error al guardar: " + e.getMessage());
        }
    }

    @PluginMethod
    public void playLastVideo(PluginCall call) {
        if (currentVideoFile == null || !currentVideoFile.exists()) {
            call.reject("No hay video para reproducir.");
            return;
        }
        Uri uri = FileProvider.getUriForFile(
                getContext(),
                getContext().getPackageName() + ".fileprovider",
                currentVideoFile
        );
        Intent intent = new Intent(Intent.ACTION_VIEW);
        intent.setDataAndType(uri, "video/mp4");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        getActivity().startActivity(intent);
        call.resolve();
    }

    @PluginMethod
    public void stopPreview(PluginCall call) {
        closeCameraOnly();
        if (call != null) call.resolve();
    }

    private void closePreviewSession() {
        if (captureSession != null) {
            try { captureSession.close(); } catch (Exception ignored) {}
            captureSession = null;
        }
    }

    private void closeCameraOnly() {
        closePreviewSession();
        if (cameraDevice != null) {
            try { cameraDevice.close(); } catch (Exception ignored) {}
            cameraDevice = null;
        }
    }

    @Override
    protected void handleOnDestroy() {
        closeCameraOnly();
        if (mediaRecorder != null) {
            mediaRecorder.release();
            mediaRecorder = null;
        }
        stopBackgroundThread();
        super.handleOnDestroy();
    }
}
