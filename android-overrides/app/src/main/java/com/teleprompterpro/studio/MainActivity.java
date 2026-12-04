package com.teleprompterpro.studio;

import android.Manifest;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.view.WindowManager;
import android.webkit.PermissionRequest;
import android.webkit.WebView;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.core.content.ContextCompat;

import com.getcapacitor.BridgeActivity;
import com.getcapacitor.BridgeWebChromeClient;

import java.util.ArrayList;
import java.util.List;

public class MainActivity extends BridgeActivity {

    private PermissionRequest pendingWebRequest;
    private ActivityResultLauncher<String[]> mediaPermissionLauncher;

    @Override
    public void onCreate(Bundle savedInstanceState) {
        // Los plugins propios se registran ANTES de super.onCreate().
        registerPlugin(VideoSaverPlugin.class);
        super.onCreate(savedInstanceState);

        mediaPermissionLauncher = registerForActivityResult(
                new ActivityResultContracts.RequestMultiplePermissions(),
                result -> {
                    PermissionRequest request = pendingWebRequest;
                    pendingWebRequest = null;
                    if (request != null) {
                        grantAllowedResources(request);
                    }
                });

        // La pantalla no debe apagarse mientras se lee o se graba.
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        WebView webView = getBridge().getWebView();
        webView.getSettings().setMediaPlaybackRequiresUserGesture(false);

        // Se extiende el cliente de Capacitor para conservar confirm(), consola, etc.
        webView.setWebChromeClient(new BridgeWebChromeClient(getBridge()) {
            @Override
            public void onPermissionRequest(final PermissionRequest request) {
                runOnUiThread(() -> handleWebPermission(request));
            }

            @Override
            public void onPermissionRequestCanceled(PermissionRequest request) {
                if (pendingWebRequest == request) {
                    pendingWebRequest = null;
                }
            }
        });

        // Botón "atrás": la web decide primero; si no, la app pasa a segundo plano sin cerrarse.
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                webView.evaluateJavascript(
                        "Boolean(window.handleAndroidBack && window.handleAndroidBack())",
                        handled -> {
                            if (!"true".equals(handled)) {
                                moveTaskToBack(true);
                            }
                        });
            }
        });
    }

    private void handleWebPermission(PermissionRequest request) {
        // Solo el contenido local de la app puede usar cámara y micrófono.
        if (!"localhost".equals(request.getOrigin().getHost())) {
            request.deny();
            return;
        }

        List<String> missing = new ArrayList<>();
        for (String resource : request.getResources()) {
            String permission = androidPermissionFor(resource);
            if (permission != null && !isGranted(permission)) {
                missing.add(permission);
            }
        }

        if (missing.isEmpty()) {
            grantAllowedResources(request);
            return;
        }

        if (pendingWebRequest != null) {
            pendingWebRequest.deny();
        }
        pendingWebRequest = request;
        mediaPermissionLauncher.launch(missing.toArray(new String[0]));
    }

    private void grantAllowedResources(PermissionRequest request) {
        List<String> allowed = new ArrayList<>();
        for (String resource : request.getResources()) {
            String permission = androidPermissionFor(resource);
            if (permission != null && isGranted(permission)) {
                allowed.add(resource);
            }
        }
        if (allowed.isEmpty()) {
            request.deny();
        } else {
            request.grant(allowed.toArray(new String[0]));
        }
    }

    private String androidPermissionFor(String webResource) {
        if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(webResource)) {
            return Manifest.permission.CAMERA;
        }
        if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(webResource)) {
            return Manifest.permission.RECORD_AUDIO;
        }
        return null;
    }

    private boolean isGranted(String permission) {
        return ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED;
    }
}
