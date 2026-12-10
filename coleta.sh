#!/bin/sh
# coleta.sh — coleta da caixa para a kit do app-alvo.
# Roda em Ubuntu (caixa) e Android (toybox): shebang /bin/sh, sem bash.
#
#   sh coleta.sh                   # acha o pendrive e coleta
#   sh coleta.sh /caminho          # força o caminho do pendrive/saída
#   sh coleta.sh --instalar        # 1x: liga o modo automático (udev + auto.sh)
#   sh coleta.sh --frida           # coleta frida + TLS em claro do portal (avisa se faltar)
#   sh coleta.sh --heap            # coleta heap também (root para smaps)
#   sh coleta.sh --no-push         # não sobe no GitHub
#   sh coleta.sh --token=ghp_xxx   # token direto
#
# Saída: CAIXA_<data>/ + MANIFESTO.txt + .tar.gz no pendrive e, com token,
# em github.com/cfigueiroa/caixa-preta. Tudo que faltar vira "falta:" no
# 00-log.txt e no resumo final. Nenhum comando externo aborta a coleta.

# Alvos do app (edite aqui se o pacote mudar): PKG/PKG2 sao os unicos nomes de pacote no script.
PKG=com.interactive.brasiliptv
PKG2=com.swl.classichtvmarket
REPO=cfigueiroa/caixa-preta
TS=$(date +%Y%m%d_%H%M)
NOPUSH=0; INSTALL=0; FRIDA=0; HEAP=0; PEND_ARG=""; TOKEN_ARG=""
for a in "$@"; do
  case "$a" in
    --no-push) NOPUSH=1 ;;
    --instalar) INSTALL=1 ;;
    --frida) FRIDA=1 ;;
    --heap) HEAP=1 ;;
    --token=*) TOKEN_ARG=${a#--token=} ;;
    *) [ -z "$PEND_ARG" ] && PEND_ARG=$a ;;
  esac
done

say(){ echo ""; echo ">>> $*"; }
log(){ echo "[$(date +%H:%M:%S)] $*" >> "$OUT/00-log.txt"; echo "    $*"; }
have(){ command -v "$1" >/dev/null 2>&1; }

# ---------- plataforma ----------
ANDROID=0; [ -f /system/build.prop ] && ANDROID=1
SU=""
if [ "$ANDROID" = 1 ]; then
  # Android: tenta "su 0", "su -c", "su" (toybox e Magisk variam)
  for c in "su 0" "su -c" "su"; do
    # shellcheck disable=SC2086
    $c id 2>/dev/null | grep -q 'uid=0' && { SU=$c; break; }
  done
  SDB=/sdcard
else
  [ "$(id -u)" = 0 ] || { have sudo && SU=sudo; }
  SDB=""
fi
run(){
  if [ -n "$SU" ]; then
    # shellcheck disable=SC2086
    $SU sh -c "$1"
  else
    sh -c "$1"
  fi
}

# ---------- --instalar: modo automático ao plugar (1x, idempotente) ----------
if [ "$INSTALL" = 1 ]; then
  say "INSTALANDO O MODO AUTOMÁTICO (plugar CAIXA = coletar)"
  # CDPATH= é prefixo de atribuição (shellcheck SC1007)
  # shellcheck disable=SC1007
  SELF=$(CDPATH= cd -- "$(dirname -- "$0")" 2>/dev/null && pwd) || SELF=$(dirname -- "$0")
  AUTO=$SELF/auto.sh
  RULES=$SELF/caixa-udev.rules
  TMPD=${TMPDIR:-/tmp}
  ISUDO=""
  [ "$(id -u)" = 0 ] || { have sudo && ISUDO=sudo; }

  if [ ! -f "$AUTO" ] && have curl; then
    echo ">>> auto.sh ausente ao lado do script; baixando de $REPO"
    curl -fsSL "https://raw.githubusercontent.com/$REPO/main/auto.sh" -o "$TMPD/auto.sh" 2>/dev/null && AUTO=$TMPD/auto.sh
  fi
  if [ ! -f "$AUTO" ]; then
    say "FALTOU: auto.sh (nem ao lado de coleta.sh nem no repo $REPO)"
    exit 1
  fi

  # shellcheck disable=SC2086
  $ISUDO mkdir -p /usr/local/lib/caixa 2>/dev/null || mkdir -p /usr/local/lib/caixa 2>/dev/null
  # shellcheck disable=SC2086
  if $ISUDO cp "$AUTO" /usr/local/lib/caixa/auto.sh 2>/dev/null || cp "$AUTO" /usr/local/lib/caixa/auto.sh 2>/dev/null; then
    # shellcheck disable=SC2086
    $ISUDO chmod 755 /usr/local/lib/caixa/auto.sh 2>/dev/null || chmod 755 /usr/local/lib/caixa/auto.sh
    echo ">>> ok: /usr/local/lib/caixa/auto.sh"
  else
    echo ">>> FALTOU: /usr/local/lib/caixa/auto.sh — rode com sudo: sudo sh coleta.sh --instalar"
  fi

  if [ ! -f "$RULES" ]; then
    cat > "$TMPD/99-caixa.rules" <<'RULES_EOF'
# caixa: pendrive com rótulo CAIXA dispara a coleta (auto.sh).
ACTION=="add|change", SUBSYSTEM=="block", ENV{DEVTYPE}=="partition", ENV{ID_FS_LABEL}=="CAIXA", RUN+="/usr/local/lib/caixa/auto.sh %E{DEVNAME}"
RULES_EOF
    RULES=$TMPD/99-caixa.rules
  fi
  # shellcheck disable=SC2086
  if $ISUDO cp "$RULES" /etc/udev/rules.d/99-caixa.rules 2>/dev/null || cp "$RULES" /etc/udev/rules.d/99-caixa.rules 2>/dev/null; then
    echo ">>> ok: /etc/udev/rules.d/99-caixa.rules"
  else
    echo ">>> FALTOU: /etc/udev/rules.d/99-caixa.rules — rode com sudo: sudo sh coleta.sh --instalar"
  fi

  if have udevadm; then
    # shellcheck disable=SC2086
    if $ISUDO udevadm control --reload-rules && $ISUDO udevadm trigger; then
      echo ">>> ok: udev recarregado"
    else
      echo ">>> AVISO: udevadm falhou — rode à mão: udevadm control --reload-rules && udevadm trigger"
    fi
  else
    echo ">>> AVISO: udevadm ausente — regra gravada; recarregue quando der (udevadm control --reload-rules)"
  fi

  say "INSTALADO. Plugue o pendrive CAIXA e espere o CAIXA-PRONTO.txt na raiz dele."
  say "Para coletar agora: sh $0"
  exit 0
fi

# ---------- pendrive ----------
writ(){ [ -d "$1" ] && touch "$1/.caixa-t" 2>/dev/null && { rm -f "$1/.caixa-t"; return 0; }; return 1; }
find_pend(){
  for d in /media/$USER/*/ /media/*/ /run/media/$USER/*/ /run/media/*/*/ /Volumes/*/ /mnt/usb*/ /mnt/*/ /storage/*/ /mnt/media_rw/*/; do
    case "$d" in *emulated*) continue ;; esac
    writ "$d" && { echo "${d%/}"; return 0; }
  done
  [ "$ANDROID" = 1 ] && { writ /sdcard && { echo /sdcard; return 0; }; }
  return 1
}
PEND=$PEND_ARG
[ -n "$PEND" ] || PEND=$(find_pend)
if [ -z "$PEND" ]; then
  say "PENDRIVE NÃO ACHADO. Encaixe o FAT32 e rode de novo, ou passe o caminho: sh $0 /caminho"
  exit 1
fi
PEND=${PEND%/}
OUT=$PEND/CAIXA_$TS
mkdir -p "$OUT" || { say "Não escrevi em $PEND"; exit 1; }
say "SAÍDA: $OUT"
if [ "$ANDROID" = 1 ]; then log "plataforma: android | root: ${SU:-não} | pendrive: $PEND"
else log "plataforma: linux | root: ${SU:-não} | pendrive: $PEND"; fi
# sonda o root uma vez: su/sudo sem tty falha agora e falharia em tudo depois
if [ -n "$SU" ]; then
  P=$(run "id -u 2>/dev/null" | tr -d '\r')
  if [ "$P" != 0 ]; then
    log "  falta: root ($SU) não funcionou (sem tty?); sigo sem root"
    SU=""
  fi
fi

copy(){ # $1=origem, $2=subpasta de destino
  [ -e "$1" ] || { log "  falta: $1"; return 1; }
  mkdir -p "$OUT/$2" 2>/dev/null
  cp -R "$1" "$OUT/$2/" 2>/dev/null || cat "$1" > "$OUT/$2/$(basename "$1")" 2>/dev/null
  log "  ok: $1"
}
sh_out(){ # $1=comando, $2=arquivo
  c=${1%% *}
  if have "$c"; then
    run "$1" > "$OUT/$2" 2>&1
    log "  ok: $2"
  else
    log "  falta: $c ($2)"
  fi
}

# hash: sha256sum (toybox/coreutils) -> shasum -a 256 (macOS) -> md5sum
SHA_CMD=""
for c in sha256sum shasum md5sum; do have "$c" && { SHA_CMD=$c; break; }; done
sha256(){
  case "$SHA_CMD" in
    sha256sum|md5sum) "$SHA_CMD" "$@" ;;
    shasum) shasum -a 256 "$@" ;;
    *) return 127 ;;
  esac
}

# Bases onde dados em formato Android podem estar: /sdcard no Android; no
# Ubuntu, o próprio pendrive quando traz uma cópia em sdcard/.
BASES=""
if [ "$ANDROID" = 1 ]; then
  BASES=$SDB
elif [ -d "$PEND/sdcard" ]; then
  BASES=$PEND/sdcard
fi

# ---------- 1. segredos (destravam os 430 blobs) ----------
log "== 1. segredos =="
# shellcheck disable=SC2086
for b in $BASES; do
  copy "$b/.properties" sdcard/
  copy "$b/.config" sdcard/
  copy "$b/Android/.config" sdcard/
done
if [ "$ANDROID" = 1 ]; then
  copy /system/etc/.UCERT system/
else
  for f in "$HOME/.properties" "$HOME/.config"; do copy "$f" home/; done
fi

# ---------- 2. app: onde quer que esteja ----------
log "== 2. arquivos do app =="
# shellcheck disable=SC2086
for b in $BASES; do
  copy "$b/Android/data/$PKG" android-data/
  copy "$b/Android/data/$PKG2" android-data/
  copy "$b/Android/obb/$PKG" android-obb/
done
if [ "$ANDROID" = 1 ]; then
  if [ -n "$SU" ]; then
    copy "/data/data/$PKG" data/
    copy "/data/data/$PKG2" data/
  else
    log "  falta: root (su) para /data/data/$PKG"
  fi
  PID=$(run "pidof $PKG 2>/dev/null" | tr -d '\r')
  if [ -n "$PID" ]; then
    run "cat /proc/$PID/maps" > "$OUT/proc-maps.txt" 2>/dev/null
    log "  ok: proc-maps.txt (pid $PID)"
  else
    log "  falta: pidof $PKG (app não roda? proc-maps)"
  fi
fi
if [ -d "$PEND/data/data" ]; then
  for p in "$PKG" "$PKG2"; do copy "$PEND/data/data/$p" data/; done
fi
if [ "$ANDROID" != 1 ]; then
  # Ubuntu: procura o pacote em waydroid, docker, android-x86, adb.
  # Sem find / inteiro: só os sítios onde o app pode estar, com teto de profundidade.
  for d in $(run "find /home /var /data /mnt /opt /usr/lib/android* -xdev -maxdepth 8 -type d -name '$PKG' 2>/dev/null" | head -5); do
    log "  achou $d"
    copy "$d" "ubuntu/"
    p=$(dirname "$d"); copy "$p" "ubuntu-parent/"
  done
  if have adb; then
    adb devices > "$OUT/adb-devices.txt" 2>&1
    for s in $(adb devices | awk 'NR>1 && $2=="device"{print $1}'); do
      adb -s "$s" shell "pidof $PKG" > "$OUT/adb-pid.txt" 2>&1
      adb -s "$s" shell getprop > "$OUT/adb-getprop.txt" 2>&1
      adb -s "$s" shell "dumpsys package $PKG" > "$OUT/adb-dumpsys.txt" 2>&1
      adb -s "$s" shell "logcat -d -v threadtime -b all" > "$OUT/adb-logcat.txt" 2>&1
      adb -s "$s" shell "pm path $PKG; pm path $PKG2" > "$OUT/adb-pm-path.txt" 2>&1
      log "  ok: adb $s coletado"
    done
  else
    log "  falta: adb (sem adb na box; waydroid/docker seguem pelo find acima)"
  fi
fi

# ---------- 3. sistema ----------
log "== 3. sistema =="
sh_out "uname -a" uname.txt
if [ "$ANDROID" = 1 ]; then
  sh_out "getprop" props.txt
  sh_out "pm list packages -f -3" packages-3.txt
  sh_out "dumpsys package $PKG" "dumpsys-$PKG.txt"
  sh_out "dumpsys package $PKG2" "dumpsys-$PKG2.txt"
  sh_out "logcat -d -v threadtime -b all" logcat-all.txt
  # toybox logcat pode não conhecer -b all: cai para logcat -d
  [ -s "$OUT/logcat-all.txt" ] || sh_out "logcat -d" logcat-all.txt
  sh_out "logcat -d -b crash" logcat-crash.txt
  sh_out "settings list global" settings-global.txt
else
  if [ -f /etc/os-release ]; then
    cp /etc/os-release "$OUT/os-release.txt" 2>/dev/null && log "  ok: os-release.txt" || log "  falta: ler /etc/os-release"
  else
    log "  falta: /etc/os-release"
  fi
fi
# rede: ip addr -> ifconfig -> netcfg -> /proc/net (toybox e Ubuntu variam)
if have ip; then
  run "ip addr" > "$OUT/net-addr.txt" 2>&1; log "  ok: net-addr.txt (ip addr)"
elif have ifconfig; then
  run "ifconfig -a" > "$OUT/net-addr.txt" 2>&1; log "  ok: net-addr.txt (ifconfig)"
elif have netcfg; then
  run "netcfg" > "$OUT/net-addr.txt" 2>&1; log "  ok: net-addr.txt (netcfg)"
elif [ -f /proc/net/if_inet6 ]; then
  cp /proc/net/if_inet6 "$OUT/net-addr.txt" 2>/dev/null && log "  ok: net-addr.txt (/proc/net/if_inet6)"
else
  log "  falta: ip/ifconfig/netcfg (rede)"
fi
if [ "$ANDROID" != 1 ]; then
  sh_out "df -h" df.txt
  if have free; then
    sh_out "free" free.txt
  elif [ -f /proc/meminfo ]; then
    cp /proc/meminfo "$OUT/free.txt" 2>/dev/null && log "  ok: free.txt (/proc/meminfo)" || log "  falta: free"
  else
    log "  falta: free e /proc/meminfo"
  fi
  sh_out "ps aux" ps.txt
  if have docker; then sh_out "docker ps -a" docker-ps.txt; else log "  falta: docker (sem docker na box)"; fi
  if have adb; then sh_out "adb version" adb.txt; else log "  falta: adb version"; fi
fi

# ---------- 4. frida (opcional: --frida) ----------
if [ "$FRIDA" = 1 ]; then
  log "== 4. frida =="
  if have frida-ps; then
    sh_out "frida-ps -ai" frida-apps.txt
    sh_out "frida-ps -Uai" frida-usb-apps.txt
  else
    FPID=$(run "pidof frida-server 2>/dev/null" | tr -d '\r')
    if [ -n "$FPID" ]; then
      log "  frida-server rodando (pid $FPID), mas frida-ps/frida-tools ausentes"
      log "  falta: frida-tools (pip install frida-tools) para listar apps/hooks"
    else
      log "  falta: frida-server nem frida-ps — na box: su -c '/data/local/tmp/frida-server -D &'"
    fi
  fi
fi

# ---------- 4b. TLS em claro do portal (opcional: --frida com frida CLI) ----------
# A rede do app e nativa (BoringSSL); o corpo do portal (portalCode, sn, slb,
# startPlayLive) so sai em SSL_write/SSL_read. Grava portal-ssl.txt no resultado.
if [ "$FRIDA" = 1 ] && have frida; then
  log "== 4b. ssl do portal =="
  HOOK=$SELF/ssl-hook.js
  [ -f "$HOOK" ] || HOOK=/tmp/ssl-hook.js
  APID=$(run "pidof $PKG 2>/dev/null" | tr -d '\r')
  [ -n "$APID" ] || APID=$(frida-ps -U 2>/dev/null | awk -v q="$PKG" '$NF==q{print $1}' | head -1)
  if [ -n "$APID" ] && [ -f "$HOOK" ]; then
    if command -v timeout >/dev/null 2>&1; then
      timeout 120 frida -U -p "$APID" -l "$HOOK" > "$OUT/portal-ssl.txt" 2>&1
    else
      frida -U -p "$APID" -l "$HOOK" > "$OUT/portal-ssl.txt" 2>&1 &
      FP=$!; sleep 120; kill $FP 2>/dev/null
    fi
    log "  ok: portal-ssl.txt ($(wc -c < "$OUT/portal-ssl.txt" 2>/dev/null) bytes, pid $APID)"
  else
    log "  falta: ssl-hook.js ou pid do app (suba o app e rode de novo; pid=${APID:-vazio})"
  fi
fi

# ---------- 5. heap (opcional: --heap) ----------
if [ "$HEAP" = 1 ]; then
  log "== 5. heap =="
  if have dumpsys || [ "$ANDROID" = 1 ]; then
    run "dumpsys meminfo $PKG" > "$OUT/heap-meminfo.txt" 2>&1
    log "  ok: heap-meminfo.txt ($(wc -c < "$OUT/heap-meminfo.txt" 2>/dev/null) bytes)"
  else
    log "  falta: dumpsys (heap só sai em Android ou com adb)"
  fi
  HPID=$(run "pidof $PKG 2>/dev/null" | tr -d '\r')
  if [ -n "$HPID" ] && [ -n "$SU" ]; then
    run "cat /proc/$HPID/smaps_rollup" > "$OUT/heap-smaps-rollup.txt" 2>&1 && log "  ok: heap-smaps-rollup.txt"
    run "cat /proc/$HPID/smaps" > "$OUT/heap-smaps.txt" 2>&1 && log "  ok: heap-smaps.txt"
  else
    log "  falta: root + pid do app ($PKG) para /proc/<pid>/smaps — heap detalhado (pidof vazio ou sem root)"
  fi
fi

# ---------- 6. APKs ----------
log "== 6. APKs =="
mkdir -p "$OUT/apks"
if [ "$ANDROID" = 1 ]; then
  for p in "$PKG" "$PKG2"; do
    run "pm path $p" | sed 's/^package://' | tr -d '\r' | while IFS= read -r apk; do
      [ -n "$apk" ] && { cp "$apk" "$OUT/apks/" 2>/dev/null || cat "$apk" > "$OUT/apks/$(basename "$apk")" 2>/dev/null; log "  ok: $apk"; }
    done
  done
else
  # Só os sítios onde um .apk pode estar, com teto de profundidade e 5 resultados.
  for d in $(run "find '$PEND' /home /var /data /mnt /opt /usr/lib/android* -xdev -maxdepth 8 -name '*.apk' 2>/dev/null" | grep -i -e brasil -e interactive -e classichtv -e swl | head -5); do
    cp "$d" "$OUT/apks/" 2>/dev/null && log "  ok: $d" || log "  falta: copiar $d para apks/"
  done
  [ -n "$(ls -A "$OUT/apks" 2>/dev/null)" ] || log "  falta: nenhum .apk do app encontrado"
fi

# ---------- 7. manifesto + tar ----------
log "== 7. manifesto =="
( cd "$OUT" && find . -type f ! -name MANIFESTO.txt ! -name .arquivos | sort ) > "$OUT/.arquivos"
if [ -n "$SHA_CMD" ]; then
  ( cd "$OUT" && while IFS= read -r f; do sha256 "$f"; done < .arquivos ) > "$OUT/MANIFESTO.txt"
  log "  ok: MANIFESTO.txt ($(wc -l < "$OUT/MANIFESTO.txt") arquivos, $SHA_CMD)"
else
  ( cd "$OUT" && sed 's|^\./||' .arquivos ) > "$OUT/MANIFESTO.txt"
  log "  falta: sha256sum/shasum — MANIFESTO.txt ficou só com a lista de arquivos"
fi
rm -f "$OUT/.arquivos"
TGZ=$PEND/CAIXA_$TS.tar.gz
if have tar; then
  ( cd "$PEND" && tar -czf "$TGZ" "CAIXA_$TS" ) && log "  ok: $TGZ" || log "  falta: tar falhou ($TGZ)"
else
  log "  falta: tar (sem .tar.gz)"
fi
have sync && { sync; sleep 1; sync; }

# ---------- 8. GitHub ----------
PUSH_URL=""
if [ "$NOPUSH" != 1 ]; then
  log "== 8. GitHub =="
  TOKEN=$TOKEN_ARG
  [ -z "$TOKEN" ] && [ -n "$GH_TOKEN" ] && TOKEN=$GH_TOKEN
  [ -z "$TOKEN" ] && have gh && TOKEN=$(gh auth token 2>/dev/null)
  [ -z "$TOKEN" ] && [ -f "$PEND/github-token.txt" ] && TOKEN=$(tr -d ' \r\n' < "$PEND/github-token.txt")
  [ -z "$TOKEN" ] && [ -f "$HOME/.github-token" ] && TOKEN=$(tr -d ' \r\n' < "$HOME/.github-token")
  [ -z "$TOKEN" ] && [ "$ANDROID" = 1 ] && [ -f "$SDB/github-token.txt" ] && TOKEN=$(tr -d ' \r\n' < "$SDB/github-token.txt")
  if [ -z "$TOKEN" ]; then
    log "  falta: token (gh auth token > $PEND/github-token.txt e rode de novo)"
  elif have git; then
    T=$PEND/.caixa-push
    rm -rf "$T"
    if git clone -q --depth 1 "https://x-access-token:$TOKEN@github.com/$REPO.git" "$T" 2>/dev/null; then
      rm -rf "$T/CAIXA_$TS"
      cp -R "$OUT" "$T/"
      if ( cd "$T" && git add -A && git -c user.email=kit@caixa-preta -c user.name=caixa commit -qm "caixa: CAIXA_$TS" && git push -q origin HEAD ); then
        PUSH_URL=https://github.com/$REPO/tree/main/CAIXA_$TS
        log "  ok: $PUSH_URL"
      else
        log "  falta: git push falhou"
      fi
    else
      log "  falta: clone falhou (repo $REPO existe? token com scope repo?)"
    fi
    rm -rf "$T"
  elif have curl; then
    RID=$(curl -s -X POST -H "Authorization: Bearer $TOKEN" -H "Accept: application/vnd.github+json" "https://api.github.com/repos/$REPO/releases" -d "{\"tag_name\":\"caixa-$TS\",\"name\":\"caixa $TS\"}" | grep -o '"id": *[0-9]*' | head -1 | grep -o '[0-9]*')
    if [ -n "$RID" ] && [ -f "$TGZ" ]; then
      curl -s -X POST -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/gzip" --data-binary "@$TGZ" "https://api.github.com/repos/$REPO/releases/$RID/assets?name=$(basename "$TGZ")" > "$OUT/upload.json" 2>&1
      curl -s -X POST -H "Authorization: Bearer $TOKEN" -H "Content-Type: text/plain" --data-binary "@$OUT/MANIFESTO.txt" "https://api.github.com/repos/$REPO/releases/$RID/assets?name=MANIFESTO.txt" >> "$OUT/upload.json" 2>&1
      PUSH_URL=https://github.com/$REPO/releases/tag/caixa-$TS
      log "  ok: $PUSH_URL"
    else
      log "  falta: release/asset falhou (veja upload.json)"
    fi
  else
    log "  falta: git nem curl (sem como subir)"
  fi
fi

# ---------- resumo final ----------
say "=================================================="
if [ -n "$PUSH_URL" ]; then
  say "SUBIU NO GITHUB: $PUSH_URL"
elif [ "$NOPUSH" = 1 ]; then
  say "--no-push: ficou só no pendrive"
else
  say "NÃO SUBIU NO GITHUB (sem token/clone) — ficou só no pendrive"
fi
say "NO PENDRIVE:"
say "  $OUT"
say "  $OUT/MANIFESTO.txt ($(wc -l < "$OUT/MANIFESTO.txt" 2>/dev/null) arquivos)"
if [ -f "$TGZ" ]; then say "  $TGZ"; else say "  (sem .tar.gz: tar falhou ou está ausente)"; fi
FALTAS=$(grep 'falta:' "$OUT/00-log.txt" 2>/dev/null)
if [ -n "$FALTAS" ]; then
  say "FALTOU (linhas do 00-log.txt):"
  printf '%s\n' "$FALTAS" | sed 's/^/    /'
fi
say "=================================================="
echo "$OUT"
