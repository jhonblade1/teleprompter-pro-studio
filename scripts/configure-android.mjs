// Aplica la configuración nativa sobre el proyecto generado por "cap add android".
import { cpSync, existsSync, readFileSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = join(dirname(fileURLToPath(import.meta.url)), '..');
const android = join(root, 'android');

if (!existsSync(android)) {
  console.error('No existe la carpeta android/. Ejecuta primero: npx cap add android');
  process.exit(1);
}

cpSync(join(root, 'android-overrides'), android, { recursive: true, force: true });

function patch(file, pattern, replacement) {
  const path = join(android, file);
  const text = readFileSync(path, 'utf8');
  if (!pattern.test(text)) {
    console.error(`No se encontró ${pattern} en ${file}`);
    process.exit(1);
  }
  writeFileSync(path, text.replace(pattern, replacement));
}

// Android 10+ permite guardar con MediaStore sin permisos de almacenamiento.
patch('variables.gradle', /minSdkVersion\s*=\s*\d+/, 'minSdkVersion = 29');

// Número de compilación creciente en GitHub Actions.
const build = Number(process.env.GITHUB_RUN_NUMBER || 1);
patch('app/build.gradle', /versionCode\s+\d+/, `versionCode ${build}`);

console.log('Configuración nativa aplicada.');
