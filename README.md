# Teleprompter Pro Studio

Teleprompter con grabación de video para Android. Capacitor 6, JDK 17, Android 10 o superior.

## Obtener el APK con GitHub Actions

1. Crea un repositorio vacío en GitHub.
2. Descomprime el proyecto y súbelo con Git (así no se pierde la carpeta oculta `.github`):

       cd teleprompter-pro-studio
       git init -b main
       git add .
       git commit -m "Primera versión"
       git remote add origin https://github.com/TU_USUARIO/TU_REPO.git
       git push -u origin main

3. En GitHub abre **Actions → Compilar APK** y espera a que termine.
4. En la ejecución, baja a **Artifacts** y descarga `TeleprompterProStudio-apk`.
5. Descomprime ese ZIP: dentro está `TeleprompterProStudio.apk`.

## Instalar en el Motorola Edge 30 Ultra

1. Pasa el APK al teléfono (o descárgalo desde su navegador).
2. Ábrelo y autoriza «Instalar apps desconocidas» para la app desde la que lo abres.
3. Al iniciar, acepta los permisos de cámara y micrófono.

## Compilar en tu computadora

Requiere Node 18+, JDK 17 y Android SDK (variable `ANDROID_HOME`).

    npm install
    npm run android:setup      # solo la primera vez
    npm run android:apk        # en Windows: cd android && gradlew.bat assembleDebug

APK: `android/app/build/outputs/apk/debug/app-debug.apk`.
Después de cambiar `www/` o `android-overrides/`: `npm run android:sync`.

## Estructura

    package.json, capacitor.config.json
    www/index.html                      interfaz y lógica
    android-overrides/app/src/main/
      AndroidManifest.xml               permisos
      java/.../MainActivity.java        permisos del WebView y botón atrás
      java/.../VideoSaverPlugin.java    Descargas, Galería y Compartir
      res/xml/file_paths.xml            FileProvider
    scripts/configure-android.mjs       aplica lo anterior sobre android/
    .github/workflows/build-apk.yml     compilación automática

La carpeta `android/` se genera al compilar. No la edites: cambia `android-overrides/`.

## A tener en cuenta

- **Actualizaciones:** cada ejecución de GitHub Actions firma con una clave de depuración distinta.
  Para instalar una versión nueva quizá debas desinstalar la anterior (se pierde el guion guardado;
  copia tu texto antes). Los videos en Descargas y Galería se conservan. Una clave de firma fija lo resuelve.
- **Guarda cada toma** antes de cerrar la app: hasta entonces el video está solo en memoria.
- **Duración:** a ~8 Mbps son unos 60 MB por minuto. Prefiere tomas de pocos minutos.
- **Formato:** MP4 si el WebView lo admite; si no, WebM. Actualiza «Android System WebView».
- **Encuadre:** la vista previa llena la pantalla y puede recortar bordes que sí salen en el video.
- **Sin espejo:** ni el texto ni la cámara se invierten.
- Si sales de la app mientras grabas, la grabación se detiene.

## Prueba rápida en el teléfono

1. Graba 10 segundos con la cámara frontal y otros 10 con la trasera.
2. Guarda en Descargas y en Galería, y comprueba que se reproducen con audio.
3. Prueba Compartir.
4. Cierra y abre la app: el guion y los ajustes deben seguir ahí.
