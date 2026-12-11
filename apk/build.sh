#!/bin/sh
# build.sh — empacota o APK "Caixa preta".
#
#   sh apk/build.sh          # na raiz do repo (ou de qualquer lugar)
#
# 1. Gera app/src/main/assets/kit/ com os scripts da raiz do repo (coleta.sh,
#    auto.sh, ssl-hook.js, root.sh) e o VERSION — é isso que o app embute e extrai.
# 2. ./gradlew assembleRelease (wrapper em apk/; precisa de JDK 17+).
# 3. Copia o APK assinado para apk/dist/caixa-preta.apk.
set -e
SELF=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
ROOT=$(CDPATH= cd -- "$SELF/.." && pwd)
KIT="$SELF/app/src/main/assets/kit"

mkdir -p "$KIT"
cp "$ROOT/coleta.sh" "$ROOT/auto.sh" "$ROOT/root.sh" "$ROOT/ssl-hook.js" "$KIT/"
# dirty cow: root/dirtyc0w-aarch64 (repo) ou dirtyc0w-aarch64 (espelho plano)
# — o root.sh baixa do repo se faltar; no app vem embutido (assets)
for dc in "$ROOT/root/dirtyc0w-aarch64" "$ROOT/dirtyc0w-aarch64" "$ROOT/dirtyc0w"; do
  [ -f "$dc" ] && { cp "$dc" "$KIT/dirtyc0w-aarch64"; cp "$dc" "$KIT/dirtyc0w"; break; }
done
cp "$ROOT/VERSION" "$KIT/VERSION"
echo "ok: assets/kit gerado de $ROOT"

cd "$SELF"
./gradlew assembleRelease

APK=$(find app/build/outputs/apk/release -name '*.apk' 2>/dev/null | head -1)
[ -n "$APK" ] || { echo "falta: APK em app/build/outputs/apk/release"; exit 1; }
mkdir -p dist
cp "$APK" dist/caixa-preta.apk
echo "ok: apk/dist/caixa-preta.apk ($(wc -c < dist/caixa-preta.apk | tr -d ' ') bytes)"