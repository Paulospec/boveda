#!/usr/bin/env bash
# Arma la app de Android sin Gradle: compila el núcleo en Rust para el celular (arm64)
# y lo mete en el APK junto con la parte en Java.
#   bash android/armar.sh            → android/build/Boveda.apk
#   bash android/armar.sh instalar   → además la instala por adb en el aparato conectado
#   bash android/armar.sh prueba     → copia aparte (app.boveda.prueba, «Bóveda prueba») que permite
#                                      capturas, para revisar el diseño con datos inventados; la instala
set -euo pipefail
cd "$(dirname "$0")"

SDK="$HOME/Android/Sdk"
NDK="$SDK/ndk/27.2.12479018"
BT="$SDK/build-tools/35.0.1"
PLAT="$SDK/platforms/android-35/android.jar"
ADB="${ADB:-adb}"         # en WSL se puede usar el adb.exe de Windows: ADB=/mnt/c/.../adb.exe
MIN_SDK=28
OBJETIVO_SDK=34
VERSION_CODE=6
VERSION_NAME=0.6
# Llave para firmar y su clave: solo en esta máquina, nunca en git.
# Sin ellas no se puede instalar una actualización encima (habría que desinstalar y se perdería la bóveda).
FIRMA="firma.keystore"
CLAVE_FIRMA="firma.clave"

if [ ! -f "$FIRMA" ]; then
  [ -f "$CLAVE_FIRMA" ] || (umask 077; head -c 24 /dev/urandom | base64 > "$CLAVE_FIRMA")
  keytool -genkeypair -keystore "$FIRMA" -alias boveda -keyalg RSA -keysize 3072 -validity 10000 \
    -storepass "$(cat "$CLAVE_FIRMA")" -keypass "$(cat "$CLAVE_FIRMA")" -dname "CN=Boveda" >/dev/null 2>&1
fi

# 1) Núcleo en Rust → libboveda.so
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android${MIN_SDK}-clang"
cargo build --release --target aarch64-linux-android -p boveda-android

# 2) Java + recursos → APK
t=build/tmp
rm -rf "$t"
mkdir -p "$t/clases" "$t/gen" "$t/lib/arm64-v8a"
MANIFIESTO=app/AndroidManifest.xml
RENOMBRAR=()
SALIDA=build/Boveda.apk
if [ "${1:-}" = "prueba" ]; then
  MANIFIESTO="$t/AndroidManifest.xml"
  sed 's/android:label="Bóveda"/android:label="Bóveda prueba"/' app/AndroidManifest.xml > "$MANIFIESTO"
  RENOMBRAR=(--rename-manifest-package app.boveda.prueba)
  SALIDA=build/Boveda-prueba.apk
fi
cp ../target/aarch64-linux-android/release/libboveda.so "$t/lib/arm64-v8a/"
"$BT/aapt2" compile --dir app/res -o "$t/res.zip"
"$BT/aapt2" link -o "$t/base.apk" -I "$PLAT" --manifest "$MANIFIESTO" "${RENOMBRAR[@]}" -R "$t/res.zip" \
  --java "$t/gen" --min-sdk-version "$MIN_SDK" --target-sdk-version "$OBJETIVO_SDK" \
  --version-code "$VERSION_CODE" --version-name "$VERSION_NAME"
javac -source 8 -target 8 -bootclasspath "$PLAT:$BT/core-lambda-stubs.jar" -encoding UTF-8 -Xlint:-options \
  -nowarn -d "$t/clases" $(find app/java "$t/gen" -name '*.java')
"$BT/d8" --min-api "$MIN_SDK" --release --lib "$PLAT" --output "$t" $(find "$t/clases" -name '*.class')
cp "$t/base.apk" "$t/sin-firma.apk"
(cd "$t" && zip -q -j sin-firma.apk classes.dex && zip -q sin-firma.apk lib/arm64-v8a/libboveda.so)
"$BT/zipalign" -f -p 4 "$t/sin-firma.apk" "$t/alineada.apk"
"$BT/apksigner" sign --ks "$FIRMA" --ks-pass "file:$CLAVE_FIRMA" \
  --out "$SALIDA" "$t/alineada.apk"
rm -rf "$t"
echo "Listo: android/$SALIDA ($(du -h "$SALIDA" | cut -f1))"

if [ "${1:-}" = "instalar" ] || [ "${1:-}" = "prueba" ]; then
  apk=$SALIDA
  [[ "$ADB" == *.exe ]] && apk=$(wslpath -w "$apk")   # adb.exe de Windows necesita ruta de Windows
  "$ADB" install -r "$apk"   # -r: actualiza sin borrar la bóveda
fi
