#!/bin/sh
# root.sh — tenta root na caixa e, com ele, libera o que o kit e o app
# precisam (dumpsys, settings, monkey) sem diálogo. Roda em Ubuntu e Android.
#
#   sh root.sh            # testa, grava root.txt onde der e faz os pm grant
#   sh root.sh /caminho   # grava root.txt também nesse caminho (ex.: raiz do sdcard)
#
# Sem root: root.txt diz ROOT=0 e os caminhos tentados. Nada aborta: cada
# passo que falhar vira linha "falta:" no root.txt.

OUT=${1:-}
TS=$(date +%Y%m%d_%H%M%S)
ANDROID=0; [ -f /system/build.prop ] && ANDROID=1
PKG=com.figueiroa.caixapreta
PKG2=com.interactive.brasiliptv
SU=""
TEXTS=""

say(){ echo "$*"; }
add(){ echo "$*" >> "$ROOTF"; }

have(){ command -v "$1" >/dev/null 2>&1 || [ -x "/system/bin/$1" ] || [ -x "/system/xbin/su" -a "$1" = su ]; }

# ---------- procura root ----------
if [ "$ANDROID" = 1 ]; then
  for c in "su 0" "su -c" "su"; do
    # shellcheck disable=SC2086
    if $c id 2>/dev/null | grep -q 'uid=0'; then SU=$c; break; fi
  done
else
  [ "$(id -u)" = 0 ] && SU="sudo"
fi

ROOTF=""
for d in "$OUT" /storage/emulated/0 /sdcard "$(dirname "$0")" /tmp .; do
  [ -n "$d" ] && [ -d "$d" ] && [ -w "$d" ] && { ROOTF="$d/root.txt"; break; }
done
[ -n "$ROOTF" ] || ROOTF=./root.txt
: > "$ROOTF" 2>/dev/null || ROOTF=/tmp/root.txt.$$

add "# root.sh $TS"
add "plataforma: $( [ "$ANDROID" = 1 ] && echo android || echo linux)"
add "hostname: $(hostname 2>/dev/null)"
if [ -n "$SU" ]; then
  add "ROOT=1 via: $SU"
  add "uid: $($SU id 2>/dev/null | head -1)"
else
  add "ROOT=0 (caminhos: /system/bin/su /system/xbin/su /sbin/su /vendor/bin/su; su 0, su -c, su)"
fi

# ---------- com root: pm grant no próprio app e no app da caixa ----------
if [ -n "$SU" ]; then
  for p in "$PKG" "$PKG2"; do
    run_pm(){ $SU pm grant "$1" "$2" 2>&1; }
    for perm in android.permission.DUMP \
                android.permission.WRITE_SECURE_SETTINGS \
                android.permission.SET_ACTIVITY_WATCHER \
                android.permission.READ_EXTERNAL_STORAGE \
                android.permission.WRITE_EXTERNAL_STORAGE; do
      R=$(run_pm "$p" "$perm" 2>&1)
      case "$R" in
        *Unknown*|*error:*|*"Unknown permission"*) : ;;  # não existe nesta versão
        *) add "grant $p $perm: ${R:-ok}" ;;
      esac
    done
  done
  add "mount -o rw,remount /system: $($SU mount -o rw,remount /system 2>&1 | head -1)"
else
  add "sem root: dumpsys/settings/monkey seguem com 'Permission Denial'; o app pede na tela"
fi

# ---------- dirtyc0w (se o binário vier no kit) ----------
SELF=$(CDPATH= cd -- "$(dirname -- "$0")" 2>/dev/null && pwd)
for c in "$SELF/dirtyc0w" /system/xbin/dirtyc0w /data/local/tmp/dirtyc0w; do
  if [ -x "$c" ]; then
    add "dirtyc0w: $c (nao roda sozinho; o app/chamada decide quando)"
    TEXTS=1
    break
  fi
done

# ---------- resultado ----------
say "root.txt: $ROOTF"
cat "$ROOTF" 2>/dev/null
# espelho no dir do app (o app lê de lá)
if [ "$ANDROID" = 1 ] && [ -n "$SU" ]; then
  for d in /data/data/$PKG/files /data/data/$PKG2/files; do
    $SU sh -c "mkdir -p $d && cp '$ROOTF' $d/root.txt && chmod 644 $d/root.txt" 2>/dev/null \
      && add "copia: $d/root.txt"
  done
fi
[ "$ANDROID" = 1 ] && [ -d /storage/emulated/0 ] && [ -w /storage/emulated/0 ] \
  && cp "$ROOTF" /storage/emulated/0/root.txt 2>/dev/null
exit 0