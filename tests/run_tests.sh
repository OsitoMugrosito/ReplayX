#!/usr/bin/env bash
# Ejecuta las pruebas de lógica pura (sin Android) con Kotlin EXACTAMENTE 2.0.20 sobre la JVM.
#
#  - Exige Kotlin 2.0.20: comprueba la versión real del compilador que va a usar.
#  - Si falla la compilación, el script se detiene en ese punto (no hay pipes ni "|| true" que lo oculten).
#  - Nunca ejecuta un JAR antiguo: borra restos anteriores y compila siempre a un directorio temporal nuevo.
#  - Las pruebas solo se ejecutan si la compilación terminó bien. RESULTADOS.txt se borra al empezar y solo se
#    escribe tras ejecutar las pruebas, así que un resultado viejo nunca puede pasar por reciente.
#
# Variables opcionales:
#   KOTLINC_HOME  carpeta de un Kotlin ya instalado (con bin/kotlinc); si no es 2.0.20, el script falla.
#   KOTLIN_CACHE  dónde guardar la copia descargada (por defecto ~/.cache/replayx/kotlin-2.0.20).
set -euo pipefail
cd "$(dirname "$0")"

KV="2.0.20"
CACHE="${KOTLIN_CACHE:-${XDG_CACHE_HOME:-$HOME/.cache}/replayx/kotlin-$KV}"
SRC="../app/src/main/java/dev/replayx"
RESULTS="RESULTADOS.txt"

die() { echo "ERROR: $*" >&2; exit 1; }

# Imprime solo el número de versión de un kotlinc (p. ej. 2.0.20).
kotlinc_version() {
  local out
  out="$("$1" -version 2>&1)" || die "no se pudo ejecutar '$1 -version'"
  sed -n 's/.*kotlinc-jvm \([0-9][0-9.]*\).*/\1/p' <<<"$out" | head -n 1
}

command -v java >/dev/null 2>&1 || die "no hay 'java' en el PATH (hace falta un JDK 17 o superior)"

# 1) Resultados y JAR anteriores fuera ANTES de hacer nada más.
rm -f "$RESULTS" /tmp/replayx-tests.jar ./replayx-tests.jar build/replayx-tests.jar

# 2) Elegir un kotlinc y exigir que sea 2.0.20.
KOTLINC=""
if [ -n "${KOTLINC_HOME:-}" ]; then
  [ -x "$KOTLINC_HOME/bin/kotlinc" ] || die "KOTLINC_HOME='$KOTLINC_HOME' no contiene bin/kotlinc"
  KOTLINC="$KOTLINC_HOME/bin/kotlinc"
else
  if command -v kotlinc >/dev/null 2>&1; then
    FOUND="$(command -v kotlinc)"
    FOUND_VER="$(kotlinc_version "$FOUND")"
    if [ "$FOUND_VER" = "$KV" ]; then
      KOTLINC="$FOUND"
    else
      echo ">> kotlinc del PATH es '${FOUND_VER:-desconocido}', se exige $KV: se usará la copia fijada de $KV"
    fi
  fi
  if [ -z "$KOTLINC" ]; then
    if [ ! -x "$CACHE/kotlinc/bin/kotlinc" ]; then
      echo ">> descargando Kotlin $KV en $CACHE"
      mkdir -p "$CACHE"
      ZIP="$(mktemp)"
      curl -fsSL --retry 3 -o "$ZIP" "https://github.com/JetBrains/kotlin/releases/download/v$KV/kotlin-compiler-$KV.zip" \
        || die "no se pudo descargar Kotlin $KV"
      unzip -q -o "$ZIP" -d "$CACHE" || die "no se pudo descomprimir Kotlin $KV"
      rm -f "$ZIP"
    fi
    KOTLINC="$CACHE/kotlinc/bin/kotlinc"
  fi
fi
VER="$(kotlinc_version "$KOTLINC")"
[ "$VER" = "$KV" ] || die "se exige Kotlin $KV pero '$KOTLINC' es '${VER:-desconocido}'"
echo ">> Kotlin $VER ($KOTLINC)"

# 3) Compilar a un directorio temporal NUEVO. Con 'set -e', si kotlinc falla el script termina aquí.
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
JAR="$WORK/replayx-tests.jar"
FILES=(
  "$SRC/RingBuffer.kt" "$SRC/FrameLimiter.kt" "$SRC/ComboLogic.kt" "$SRC/TileModel.kt"
  Check.kt RingBufferTest.kt FpsTest.kt LogicTest.kt Main.kt
)
for f in "${FILES[@]}"; do [ -f "$f" ] || die "falta el archivo $f"; done
echo ">> compilando ${#FILES[@]} archivos"
"$KOTLINC" "${FILES[@]}" -include-runtime -d "$JAR"
[ -s "$JAR" ] || die "la compilación terminó sin generar $JAR"

# 4) Solo si se llegó hasta aquí (compilación correcta) se ejecutan las pruebas.
echo ">> ejecutando pruebas"
set +e
java -Xmx512m -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -jar "$JAR" 2>&1 | tee "$WORK/salida.txt"
STATUS="${PIPESTATUS[0]}"
set -e

{
  echo "ReplayX · resultados de las pruebas ($(date -u +%F))"
  echo "Kotlin $VER · $(java -version 2>&1 | head -n 1)"
  echo
  cat "$WORK/salida.txt"
} > "$RESULTS"

[ "$STATUS" -eq 0 ] || { echo "ERROR: las pruebas fallaron (código $STATUS)" >&2; exit "$STATUS"; }
echo ">> OK. Resultados en tests/$RESULTS"
