#!/bin/sh
# coleta.sh — grava arquivos do aparelho no pendrive e envia para o
# habeas.courses. Roda em Ubuntu e Android (toybox): shebang /bin/sh, sem bash.
#
#   sh coleta.sh                   # acha o pendrive e coleta
#   sh coleta.sh /caminho          # força o caminho do pendrive/saída
#   sh coleta.sh --instalar        # 1x: liga o modo automático (udev + auto.sh)
#   sh coleta.sh --frida           # instrumentação: grava o que o app fala na rede (avisa se faltar)
#   sh coleta.sh --heap            # também grava informações de memória (administrador para smaps)
#   sh coleta.sh --app             # abre o app antes (monkey + 20 s) e coleta com ele vivo
#   sh coleta.sh --shell           # abre acesso remoto na caixa (ssh; tailscale/cloudflared se houver)
#   sh coleta.sh --root            # força a sonda de root (roda root.sh ao lado; grava root.txt)
#   sh coleta.sh --no-push         # não sobe em lugar nenhum (fica só no pendrive)
#   sh coleta.sh --out=/caminho    # força o dir de saída (mesmo que o 1º argumento)
#   sh coleta.sh --token=ghp_xxx   # token do GitHub direto
#   sh coleta.sh --url=https://x   # base do habeas (default https://habeas.courses)
#   sh coleta.sh --hc-token=xxx    # token do habeas direto
#   sh coleta.sh --scp=user@host:  # destino scp (default caio@mac-a.local:)
#
# Saída: CAIXA_<data>/ + MANIFESTO.txt + .tar.gz no pendrive e, pela primeira que
# funcionar: (1) habeas.courses, (2) GitHub (github.com/cfigueiroa/caixa-preta),
# (3) scp para CAIXA_SCP, (4) fica só no pendrive. Tudo que faltar vira "falta:"
# no 00-log.txt e no resumo final. Nenhum comando externo aborta a coleta.
# Se root.sh existir ao lado (ou com --root), a sonda de root roda após a seção 3
# e grava CAIXA_<data>/root.txt (ok:/falta: por sonda; ROOT=1|0 no fim).

# Alvos do app (edite aqui se o pacote mudar): PKG/PKG2 sao os unicos nomes de pacote no script.
PKG=com.interactive.brasiliptv
PKG2=com.swl.classichtvmarket
REPO=cfigueiroa/caixa-preta
HC_TOKEN_DEFAULT=0a0282c24e7607b4228fd839358734b9  # o campus aceita também o antigo c556…7b460
TS=$(date +%Y%m%d_%H%M)
NOPUSH=0; INSTALL=0; FRIDA=0; HEAP=0; APP=0; SHELLSETUP=0; ROOTSETUP=0
PEND_ARG=""; TOKEN_ARG=""; HC_URL_ARG=""; HCTOKEN_ARG=""; SCP_ARG=""
[ "${CAIXA_NOPUSH:-}" = 1 ] && NOPUSH=1
for a in "$@"; do
  case "$a" in
    --no-push) NOPUSH=1 ;;
    --instalar) INSTALL=1 ;;
    --frida) FRIDA=1 ;;
    --heap) HEAP=1 ;;
    --app) APP=1 ;;
    --shell) SHELLSETUP=1 ;;
    --root) ROOTSETUP=1 ;;
    --token=*) TOKEN_ARG=${a#--token=} ;;
    --out=*) PEND_ARG=${a#--out=} ;;
    --url=*) HC_URL_ARG=${a#--url=} ;;
    --hc-token=*) HCTOKEN_ARG=${a#--hc-token=} ;;
    --scp=*) SCP_ARG=${a#--scp=} ;;
    *) [ -z "$PEND_ARG" ] && PEND_ARG=$a ;;
  esac
done

say(){ echo ""; echo ">>> $*"; }
log(){ echo "[$(date +%H:%M:%S)] $*" >> "$OUT/00-log.txt"; echo "    $*"; }
have(){ command -v "$1" >/dev/null 2>&1 || [ -x "/system/bin/$1" ] || [ -x "/system/xbin/$1" ]; }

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
  # app sem /sdcard montado (ou sem permissao de armazenamento): raiz real
  [ -d "$SDB/Android" ] || SDB=/storage/emulated/0
else
  [ "$(id -u)" = 0 ] || { have sudo && SU=sudo; }
  SDB=""
fi
run(){
  if [ -n "$SU" ]; then
    # shellcheck disable=SC2086
    PATH=/system/bin:/system/xbin:/vendor/bin:/sbin:/usr/sbin:$PATH $SU sh -c "$1"
  else
    PATH=/system/bin:/system/xbin:/vendor/bin:/sbin:/usr/sbin:$PATH sh -c "$1"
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

# ---------- pendrive / raiz gravável ----------
# v1.6: escolha por espaço livre (a caixa real: /data 99% cheio e o FUSE de
# /storage/emulated dá "no space left", mas o cartão SD tem GB livres).
# 1º /storage/<UUID> com >=200 MB livres e gravável; depois os demais sítios.
writ(){ [ -d "$1" ] && touch "$1/.caixa-t" 2>/dev/null && { rm -f "$1/.caixa-t"; return 0; }; return 1; }
LIVRE_MIN_KB=$((200 * 1024))   # 200 MB
livre_kb(){ df -k "$1" 2>/dev/null | awk 'NR==2{print $4}'; }
total_kb(){ df -k "$1" 2>/dev/null | awk 'NR==2{print $2}'; }
espaco_ok(){ K=$(livre_kb "$1"); [ -n "$K" ] && [ "$K" -ge "$LIVRE_MIN_KB" ] 2>/dev/null; }
find_pend(){ # $1 (opcional): dir a pular (o que já falhou)
  for d in /storage/*/; do
    case "$d" in *emulated*) continue ;; esac
    [ "${d%/}" = "$1" ] && continue
    writ "$d" && espaco_ok "$d" && { echo "${d%/}"; return 0; }
  done
  for d in /media/$USER/*/ /media/*/ /run/media/$USER/*/ /run/media/*/*/ /Volumes/*/ /mnt/usb*/ /mnt/*/ /storage/*/ /mnt/media_rw/*/; do
    case "$d" in *emulated*) continue ;; esac
    [ "${d%/}" = "$1" ] && continue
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
KL=$(livre_kb "$PEND"); KT=$(total_kb "$PEND")
say "SAÍDA: $PEND (livre: ${KL:-?} KB, total: ${KT:-?} KB)"
OUT=$PEND/CAIXA_$TS
mkdir -p "$OUT" || { say "Não escrevi em $PEND"; exit 1; }
if [ "$ANDROID" = 1 ]; then log "plataforma: android | administrador: ${SU:-não} | pendrive: $PEND"
else log "plataforma: linux | administrador: ${SU:-não} | pendrive: $PEND"; fi
# testa o administrador uma vez: su/sudo sem tty falha agora e falharia em tudo depois
if [ -n "$SU" ]; then
  P=$(run "id -u 2>/dev/null" | tr -d '\r')
  if [ "$P" != 0 ]; then
    log "  falta: administrador ($SU) não funcionou (sem tty?); sigo sem administrador"
    SU=""
  fi
fi

# ---------- 0. --shell: acesso remoto na caixa para a casa entrar ----------
if [ "$SHELLSETUP" = 1 ]; then
  say "ABRINDO ACESSO REMOTO NA CAIXA"
  SHELLOUT=$PEND/CAIXA-SHELL.txt
  if [ "$ANDROID" = 1 ]; then
    AID=$(run "id -u 2>/dev/null" | tr -d '\r')
    SPID=$(run "pidof $PKG 2>/dev/null" | tr -d '\r')
    MODEL=$(run "getprop ro.product.model 2>/dev/null" | tr -d '\r')
    {
      echo "metodo: adb (se houver) + su"
      echo "modelo: ${MODEL:-desconhecido}"
      echo "su: ${SU:-nao disponivel (ligue Depuracao USB/administrador nas Opcoes do desenvolvedor)}"
      echo "uid via su: ${AID:-?}"
      echo "pidof $PKG: ${SPID:-app nao roda}"
      echo "comando: adb shell   # depois, na caixa: ${SU:-su} -c '<comando>'"
    } > "$SHELLOUT" 2>/dev/null
    if [ -n "$SU" ] && [ "$AID" = 0 ]; then
      log "  acesso: ok: adb + su confirmados ($SHELLOUT)"
    else
      log "  acesso: falta: su não confirmou administrador (adb ainda serve para o resto); $SHELLOUT"
    fi
  else
    ISUDO=""
    [ "$(id -u)" = 0 ] || { have sudo && ISUDO=sudo; }
    if ! have sshd && [ ! -x /usr/sbin/sshd ]; then
      # shellcheck disable=SC2086
      if $ISUDO apt-get update -y >/dev/null 2>&1 && $ISUDO apt-get install -y openssh-server >/dev/null 2>&1; then
        log "  acesso: ok: openssh-server instalado"
      else
        log "  acesso: falta: apt-get install openssh-server falhou (sudo? sem rede?)"
      fi
    fi
    AUTHKEY=$PEND/authorized_keys.caixa
    if [ -f "$AUTHKEY" ]; then
      mkdir -p "$HOME/.ssh" 2>/dev/null && chmod 700 "$HOME/.ssh" 2>/dev/null
      cat "$AUTHKEY" >> "$HOME/.ssh/authorized_keys" 2>/dev/null
      chmod 600 "$HOME/.ssh/authorized_keys" 2>/dev/null
      log "  acesso: ok: authorized_keys.caixa gravada em ~/.ssh/authorized_keys"
    else
      log "  acesso: falta: authorized_keys.caixa ausente no pendrive"
    fi
    SVC=""
    for s in ssh sshd; do
      # shellcheck disable=SC2086
      $ISUDO systemctl enable --now "$s" >/dev/null 2>&1 && { SVC=$s; break; }
    done
    if [ -n "$SVC" ]; then
      log "  acesso: ok: systemctl enable --now $SVC"
    else
      log "  acesso: falta: systemctl enable --now ssh/sshd falhou"
    fi
    if [ "$(id -u)" = 0 ] || sudo -n true 2>/dev/null; then
      log "  acesso: ok: sudo já sem senha (ou já administrador)"
    else
      U=$(id -un)
      [ -f /etc/sudoers.d/caixa ] && cp /etc/sudoers.d/caixa /etc/sudoers.d/caixa.bak 2>/dev/null
      if $ISUDO sh -c "echo '$U ALL=(ALL) NOPASSWD:ALL' > /etc/sudoers.d/caixa && chmod 440 /etc/sudoers.d/caixa" 2>/dev/null; then
        log "  acesso: ok: /etc/sudoers.d/caixa ($U sem senha)"
      else
        log "  acesso: falta: gravar /etc/sudoers.d/caixa (sem sudo?)"
      fi
    fi
    TUNNEL_URL=""
    if have tailscale; then
      TSKEY=""
      [ -f "$PEND/tailscale-authkey.txt" ] && TSKEY=$(tr -d ' \r\n' < "$PEND/tailscale-authkey.txt")
      if [ -n "$TSKEY" ]; then
        # shellcheck disable=SC2086
        if $ISUDO tailscale up --authkey="$TSKEY" >/dev/null 2>&1; then
          TUNNEL_URL=$($ISUDO tailscale ip -4 2>/dev/null | head -1)
          log "  acesso: ok: tailscale up (${TUNNEL_URL:-sem ip})"
        else
          log "  acesso: falta: tailscale up falhou"
        fi
      else
        log "  acesso: falta: tailscale-authkey.txt ausente/vazio no pendrive"
      fi
    else
      log "  acesso: tailscale ausente, tentando cloudflared"
      CFB=cloudflared
      if ! have cloudflared; then
        CFB=/tmp/cloudflared
        if [ ! -x "$CFB" ] && have curl; then
          case "$(uname -m)" in
            x86_64) CFARCH=amd64 ;;
            aarch64|arm64) CFARCH=arm64 ;;
            armv7l) CFARCH=arm ;;
            *) CFARCH="" ;;
          esac
          if [ -n "$CFARCH" ]; then
            curl -fsSL "https://github.com/cloudflare/cloudflared/releases/latest/download/cloudflared-linux-$CFARCH" -o "$CFB" 2>/dev/null && chmod +x "$CFB"
          fi
        fi
      fi
      if have "$CFB" || [ -x "$CFB" ]; then
        "$CFB" tunnel --url ssh://localhost:22 > "$PEND/.cloudflared.log" 2>&1 &
        CFPID=$!
        i=0
        while [ $i -lt 15 ]; do
          TUNNEL_URL=$(grep -o 'https://[A-Za-z0-9.-]*trycloudflare.com' "$PEND/.cloudflared.log" 2>/dev/null | head -1)
          [ -n "$TUNNEL_URL" ] && break
          i=$((i + 1)); sleep 1
        done
        if [ -n "$TUNNEL_URL" ]; then
          log "  acesso: ok: cloudflared ($TUNNEL_URL, pid $CFPID)"
        else
          log "  acesso: falta: cloudflared não publicou URL em 15s (veja .cloudflared.log, pid $CFPID)"
        fi
      else
        log "  acesso: falta: cloudflared ausente e download falhou (sem tailscale nem cloudflared)"
      fi
    fi
    {
      echo "hostname: $(hostname 2>/dev/null)"
      echo "usuario: $(id -un)"
      echo "porta: 22"
      have ip && { echo "ip:"; run "ip -4 addr" 2>/dev/null | sed 's/^/  /'; }
      echo "acesso remoto: ${TUNNEL_URL:-nenhum}"
      case "$TUNNEL_URL" in
        *trycloudflare.com) echo "ssh (via cloudflared, precisa cloudflared access ou proxy ssh):" ;
          echo "  ssh -o ProxyCommand='cloudflared access tcp --hostname $TUNNEL_URL' $(id -un)@localhost" ;;
        "") : ;;
        *) echo "ssh: ssh $(id -un)@$TUNNEL_URL" ;;
      esac
    } > "$SHELLOUT" 2>/dev/null
    log "  acesso: ok: $SHELLOUT"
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

# ---------- 1. arquivos do app (destravam os 430 blobs) ----------
log "== 1. arquivos do app =="
# raiz gravável escolhida: CAIXA-SHELL.txt e root.txt sempre no tar (v1.6)
for f in CAIXA-SHELL.txt root.txt; do
  [ -e "$PEND/$f" ] && copy "$PEND/$f" raiz/
done
# shellcheck disable=SC2086
for b in $BASES; do
  copy "$b/.properties" sdcard/
  copy "$b/.config" sdcard/
  copy "$b/Android/.config" sdcard/
  # o app do kit grava aqui o ip:porta do shell
  [ -e "$b/CAIXA-SHELL.txt" ] && copy "$b/CAIXA-SHELL.txt" sdcard/
  [ -e "$b/github-token.txt" ] && copy "$b/github-token.txt" sdcard/
  [ -e "$b/caixa-token.txt" ] && copy "$b/caixa-token.txt" sdcard/
done
if [ "$ANDROID" = 1 ]; then
  copy /system/etc/.UCERT system/
else
  for f in "$HOME/.properties" "$HOME/.config"; do copy "$f" home/; done
fi

# ---------- 1b. app aberto (--app): o app vivo reescreve slb/Properties/Documents ----------
if [ "$APP" = 1 ]; then
  log "== app aberto (--app) =="
  run "monkey -p $PKG -c android.intent.category.LAUNCHER 1" >/dev/null 2>&1 \
    || run "am start -a android.intent.action.MAIN -n $PKG/.SplashActivity" >/dev/null 2>&1 \
    || { LA=$(run "cmd package resolve-activity --brief $PKG 2>/dev/null" | tail -1 | tr -d '\r'); [ -n "$LA" ] && run "am start -n $LA" >/dev/null 2>&1; } \
    || log "  falta: monkey/am start para abrir $PKG"
  sleep 20
  AP=$(run "pidof $PKG 2>/dev/null" | tr -d '\r')
  log "  pid do app: ${AP:-vazio (app nao abriu?)}"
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
    log "  falta: administrador (su) para /data/data/$PKG"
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
    log "  falta: adb (se houver; sem adb na caixa; waydroid/docker seguem pelo find acima)"
  fi
fi

# ---------- 3. sistema ----------
log "== 3. sistema =="
sh_out "uname -a" uname.txt
if [ "$ANDROID" = 1 ]; then
  sh_out "getprop" props.txt
  sh_out "pm list packages -f -3" packages-3.txt
  sh_out "dumpsys package $PKG 2>&1" "dumpsys-$PKG.txt"
  sh_out "dumpsys package $PKG2 2>&1" "dumpsys-$PKG2.txt"
  sh_out "logcat -d -v threadtime -b all" logcat-all.txt
  # toybox logcat pode não conhecer -b all: cai para logcat -d
  [ -s "$OUT/logcat-all.txt" ] || sh_out "logcat -d" logcat-all.txt
  sh_out "logcat -d -b crash" logcat-crash.txt
  sh_out "settings list global 2>&1" settings-global.txt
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
  if have docker; then sh_out "docker ps -a" docker-ps.txt; else log "  falta: docker (sem docker na caixa)"; fi
  if have adb; then sh_out "adb version" adb.txt; else log "  falta: adb version"; fi
fi

# ---------- 3b. root (sondagens do root.sh; --root força, baixa do repo se faltar) ----------
# shellcheck disable=SC1007
DIR=$(CDPATH= cd -- "$(dirname -- "$0")" 2>/dev/null && pwd) || DIR=$(dirname -- "$0")
if [ "$ROOTSETUP" = 1 ] || [ -f "$DIR/root.sh" ]; then
  log "== root (sondagens) =="
  TMPD=${TMPDIR:-/tmp}
  RSH=$DIR/root.sh
  if [ ! -f "$RSH" ] && have curl; then
    echo ">>> root.sh ausente ao lado do coleta.sh; baixando de $REPO"
    curl -fsSL "https://raw.githubusercontent.com/$REPO/main/root.sh" -o "$TMPD/root.sh" 2>/dev/null && RSH=$TMPD/root.sh
  fi
  if [ -f "$RSH" ]; then
    # $OUT vai como $1: root.sh grava o root.txt E as evidências da sonda 9
    # (apks/installed-*.apk, dalvik-cache/, data-data-*.txt) DENTRO de $OUT —
    # o tar da seção 7 já as inclui. O stdout é reserva: só vira root.txt se o
    # root.sh falhar antes de gravar (evita duplicar as linhas do emit).
    sh "$RSH" "$OUT" > "$TMPD/root-stdout.txt" 2>&1
    if [ ! -s "$OUT/root.txt" ] && [ -s "$TMPD/root-stdout.txt" ]; then
      cat "$TMPD/root-stdout.txt" > "$OUT/root.txt"
    fi
    rm -f "$TMPD/root-stdout.txt"
    log "  ok: root.txt ($(wc -l < "$OUT/root.txt" 2>/dev/null | tr -d ' ') linhas)"
    grep -E '^(ROOT=|sonda-root:)' "$OUT/root.txt" 2>/dev/null | while IFS= read -r l; do log "  $l"; done
    if [ -d "$OUT/dalvik-cache" ]; then
      NDK=$(ls "$OUT/dalvik-cache" 2>/dev/null | wc -l | tr -d ' ')
      DCKB=$(du -sk "$OUT/dalvik-cache" 2>/dev/null | awk '{print $1}')
      log "  ok: dalvik-cache/ ($NDK arquivos, ${DCKB:-?} KB) — no tar"
    fi
    for f in "$OUT"/apks/installed-*.apk; do
      [ -f "$f" ] && log "  ok: apks/$(basename "$f") ($(wc -c < "$f" | tr -d ' ') bytes) — no tar"
    done
  else
    log "  falta: root.sh (nem ao lado do coleta.sh nem no repo $REPO)"
  fi
fi

# ---------- 4. instrumentação (opcional: --frida) ----------
if [ "$FRIDA" = 1 ]; then
  log "== 4. instrumentação =="
  if have frida-ps; then
    sh_out "frida-ps -ai" frida-apps.txt
    sh_out "frida-ps -Uai" frida-usb-apps.txt
  else
    FPID=$(run "pidof frida-server 2>/dev/null" | tr -d '\r')
    if [ -n "$FPID" ]; then
      log "  frida-server rodando (pid $FPID), mas frida-ps/frida-tools ausentes"
      log "  falta: frida-tools (pip install frida-tools) para listar apps/hooks"
    else
      log "  falta: frida-server nem frida-ps — na caixa: su -c '/data/local/tmp/frida-server -D &'"
    fi
  fi
fi

# ---------- 4b. o que o app fala na rede (opcional: --frida com frida CLI) ----------
# A rede do app e nativa (BoringSSL): o que o app fala (identificadores do
# aparelho, slb, startPlayLive) so sai em SSL_write/SSL_read. Grava tudo em
# portal-ssl.txt no resultado.
FARGS=""; if [ "$FRIDA" = 1 ] && ! have frida && [ "$ANDROID" = 1 ]; then
  FS=$(run "ls /data/local/tmp/frida-server* 2>/dev/null | head -1" | tr -d '\r')
  if [ -n "$FS" ]; then
    log "  subindo $FS"
    run "sh -c '$FS -D >/dev/null 2>&1 &'" 2>/dev/null; sleep 3
    have frida || log "  falta: frida CLI (pip install frida-tools) para o hook; frida-server subiu em 127.0.0.1:27042"
  fi
fi
if [ "$FRIDA" = 1 ] && have frida; then
  log "== 4b. o que o app fala na rede =="
  FARGS="-H 127.0.0.1:27042"
  HOOK=$SELF/ssl-hook.js
  [ -f "$HOOK" ] || HOOK=/tmp/ssl-hook.js
  APID=$(run "pidof $PKG 2>/dev/null" | tr -d '\r')
  [ -n "$APID" ] || APID=$(frida-ps -U 2>/dev/null | awk -v q="$PKG" '$NF==q{print $1}' | head -1)
  if [ -n "$APID" ] && [ -f "$HOOK" ]; then
    if command -v timeout >/dev/null 2>&1; then
      timeout 120 frida $FARGS -p "$APID" -l "$HOOK" > "$OUT/portal-ssl.txt" 2>&1
    else
      frida $FARGS -p "$APID" -l "$HOOK" > "$OUT/portal-ssl.txt" 2>&1 &
      FP=$!; sleep 120; kill $FP 2>/dev/null
    fi
    log "  ok: portal-ssl.txt ($(wc -c < "$OUT/portal-ssl.txt" 2>/dev/null) bytes, pid $APID)"
  else
    log "  falta: ssl-hook.js ou pid do app (suba o app e rode de novo; pid=${APID:-vazio})"
  fi
fi

# ---------- 5. informações de memória (opcional: --heap) ----------
if [ "$HEAP" = 1 ]; then
  log "== 5. informacoes de memoria =="
  if have dumpsys || [ "$ANDROID" = 1 ]; then
    run "dumpsys meminfo $PKG" > "$OUT/heap-meminfo.txt" 2>&1
    log "  ok: heap-meminfo.txt ($(wc -c < "$OUT/heap-meminfo.txt" 2>/dev/null) bytes)"
  else
    log "  falta: dumpsys (informações de memória só saem em Android ou com adb (se houver))"
  fi
  HPID=$(run "pidof $PKG 2>/dev/null" | tr -d '\r')
  if [ -n "$HPID" ] && [ -n "$SU" ]; then
    run "cat /proc/$HPID/smaps_rollup" > "$OUT/heap-smaps-rollup.txt" 2>&1 && log "  ok: heap-smaps-rollup.txt"
    run "cat /proc/$HPID/smaps" > "$OUT/heap-smaps.txt" 2>&1 && log "  ok: heap-smaps.txt"
  else
    log "  falta: administrador + pid do app ($PKG) para /proc/<pid>/smaps — memória detalhada (pidof vazio ou sem administrador)"
  fi
fi

# ---------- 6. pacotes do app (.apk) ----------
log "== 6. pacotes do app =="
mkdir -p "$OUT/apks"
if [ "$ANDROID" = 1 ]; then
  for p in "$PKG" "$PKG2"; do
    run "pm path $p" | sed 's/^package://' | tr -d '\r' | while IFS= read -r apk; do
      [ -n "$apk" ] || continue
      # base + splits: o primeiro vira <pkg>.apk, os demais <pkg>-<arquivo>
      n="$OUT/apks/$p.apk"; [ -e "$n" ] && n="$OUT/apks/$p-$(basename "$apk")"
      { cp "$apk" "$n" 2>/dev/null || cat "$apk" > "$n" 2>/dev/null; } \
        && log "  ok: $apk -> apks/$(basename "$n")" || log "  falta: copiar $apk"
    done
    # pm path vazio (sem permissao): cmd package como reserva
    if [ ! -s "$OUT/apks/$p.apk" ]; then
      alt=$(run "cmd package path $p 2>/dev/null" | sed 's/^package://' | tr -d '\r' | head -1)
      [ -n "$alt" ] && { cp "$alt" "$OUT/apks/$p.apk" 2>/dev/null || cat "$alt" > "$OUT/apks/$p.apk"; log "  ok: cmd package $alt -> apks/$p.apk"; } \
        || log "  falta: pm/cmd package $p vazio (app nao instalado ou sem permissao)"
    fi
  done
else
  # Só os sítios onde um .apk pode estar, com teto de profundidade e 5 resultados.
  for d in $(run "find '$PEND' /home /var /data /mnt /opt /usr/lib/android* -xdev -maxdepth 8 -name '*.apk' 2>/dev/null" | grep -i -e brasil -e interactive -e classichtv -e swl | head -12); do
    # guarda a pasta-mae no nome: base.apk do market nao pode apagar o base.apk do app
    n="$OUT/apks/$(printf '%s' "$d" | awk -F/ '{print $(NF-1)"_"$NF}')"
    cp "$d" "$n" 2>/dev/null && log "  ok: $d -> apks/$(basename "$n")" || log "  falta: copiar $d para apks/"
  done
  [ -n "$(ls -A "$OUT/apks" 2>/dev/null)" ] || log "  falta: nenhum .apk do app encontrado"
fi

# ---------- 7. lista de arquivos com somas + tar ----------
log "== 7. lista de arquivos com somas =="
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
tgz_ok(){ S=$(wc -c < "$TGZ" 2>/dev/null | tr -d ' '); [ -n "$S" ] && [ "$S" -gt 0 ] 2>/dev/null; }
tar_em(){ # tar no dir atual; rc e tamanho conferidos (v1.6)
  rm -f "$TGZ" 2>/dev/null
  ( cd "$PEND" && tar -czf "$TGZ" "CAIXA_$TS" )
  RC=$?
  if [ "$RC" = 0 ] && tgz_ok; then return 0; fi
  log "  falta: tar vazio (rc=$RC, $(wc -c < "$TGZ" 2>/dev/null | tr -d ' ') bytes em $PEND)"
  return 1
}
if have tar; then
  if tar_em; then
    log "  ok: $TGZ"
  else
    # próximo dir com espaço: refaz o dir de coleta lá e tenta de novo
    NEXT=$(find_pend "$PEND") || NEXT=""
    if [ -n "$NEXT" ] && [ "$NEXT" != "$PEND" ]; then
      log "  tentando o próximo dir: $NEXT (livre: $(livre_kb "$NEXT") KB)"
      mkdir -p "$NEXT/CAIXA_$TS" 2>/dev/null && cp -R "$OUT/." "$NEXT/CAIXA_$TS/" 2>/dev/null
      PEND=$NEXT; OUT=$PEND/CAIXA_$TS; TGZ=$PEND/CAIXA_$TS.tar.gz
      tar_em && log "  ok: $TGZ"
    else
      log "  falta: nenhum outro dir com espaço para o tar"
    fi
  fi
else
  log "  falta: tar (sem .tar.gz)"
fi
have sync && { sync; sleep 1; sync; }

# ---------- 8. cadeia de destino: habeas -> GitHub -> scp -> pendrive ----------
PUSH_URL=""; DEST_USED=""

habeas_try(){
  NAME=$(basename "$TGZ")
  if have curl; then
    SIZE=$(wc -c < "$TGZ" 2>/dev/null | tr -d ' ')
    CODE=""; BODY=""
    if [ -n "$SIZE" ] && [ "$SIZE" -gt $((100 * 1024 * 1024)) ]; then
      CODE=413
    else
      RESP=$(curl -s -w '\n%{http_code}' -X POST --data-binary "@$TGZ" -H "x-caixa-token: $HC_TOKEN" -H "x-caixa-name: $NAME" "$HC_BASE/api/box/upload" 2>/dev/null)
      CODE=$(printf '%s' "$RESP" | tail -1)
      BODY=$(printf '%s' "$RESP" | sed '$d')
    fi
    if [ "$CODE" = 413 ]; then
      log "  habeas: arquivo grande ($SIZE bytes) — subindo em partes de 50MB"
      if have split; then
        SPLITDIR=$(mktemp -d "${TMPDIR:-/tmp}/caixa-split.XXXXXX" 2>/dev/null) || SPLITDIR="${TMPDIR:-/tmp}/caixa-split-$$"
        mkdir -p "$SPLITDIR"
        ( cd "$SPLITDIR" && split -b 50m "$TGZ" part_ )
        TOTAL=$(find "$SPLITDIR" -type f -name 'part_*' | wc -l | tr -d ' ')
        I=0; FAILED=0
        for p in "$SPLITDIR"/part_*; do
          I=$((I + 1))
          C=$(curl -s -o /dev/null -w '%{http_code}' -X POST --data-binary "@$p" -H "x-caixa-token: $HC_TOKEN" -H "x-caixa-name: $NAME" "$HC_BASE/api/box/upload?name=$NAME&part=$I&total=$TOTAL" 2>/dev/null)
          if [ "$C" != 200 ] && [ "$C" != 201 ]; then
            FAILED=1; log "  falta: habeas parte $I/$TOTAL ($C)"; break
          fi
        done
        if [ "$FAILED" = 0 ]; then
          RESP=$(curl -s -w '\n%{http_code}' -X POST -H "x-caixa-token: $HC_TOKEN" -H "x-caixa-name: $NAME" "$HC_BASE/api/box/upload?name=$NAME&commit=$TOTAL" 2>/dev/null)
          CODE=$(printf '%s' "$RESP" | tail -1)
          BODY=$(printf '%s' "$RESP" | sed '$d')
        fi
        rm -rf "$SPLITDIR"
        [ "$FAILED" = 0 ] || return 1
      else
        log "  falta: split ausente (sem como partir o tar.gz em 50MB)"
        return 1
      fi
    fi
    case "$BODY" in
      *'"ok":true'*)
        URLV=$(printf '%s' "$BODY" | grep -o '"url":"[^"]*"' | head -1 | sed 's/^"url":"//;s/"$//')
        PUSH_URL=${URLV:-$HC_BASE/api/box/$NAME}
        log "  ok: habeas $PUSH_URL"
        return 0 ;;
      *)
        log "  falta: habeas respondeu ${CODE:-?} sem ok:true"
        return 1 ;;
    esac
  elif have wget; then
    if wget -q --post-file="$TGZ" --header="x-caixa-token: $HC_TOKEN" --header="x-caixa-name: $NAME" "$HC_BASE/api/box/upload" -O "$OUT/habeas-upload.json" 2>/dev/null \
       && grep -q '"ok":true' "$OUT/habeas-upload.json" 2>/dev/null; then
      PUSH_URL="$HC_BASE/api/box/$NAME"
      log "  ok: habeas (wget) $PUSH_URL"
      return 0
    fi
    log "  falta: wget --post-file falhou (sem curl: tarball grande não parte em 50MB)"
    return 1
  else
    log "  falta: curl nem wget (sem como tentar habeas)"
    return 1
  fi
}

github_try(){
  TOKEN=$TOKEN_ARG
  [ -z "$TOKEN" ] && [ -n "$GH_TOKEN" ] && TOKEN=$GH_TOKEN
  [ -z "$TOKEN" ] && have gh && TOKEN=$(gh auth token 2>/dev/null)
  [ -z "$TOKEN" ] && [ -f "$PEND/github-token.txt" ] && TOKEN=$(tr -d ' \r\n' < "$PEND/github-token.txt")
  [ -z "$TOKEN" ] && [ -f "$HOME/.github-token" ] && TOKEN=$(tr -d ' \r\n' < "$HOME/.github-token")
  [ -z "$TOKEN" ] && [ "$ANDROID" = 1 ] && [ -f "$SDB/github-token.txt" ] && TOKEN=$(tr -d ' \r\n' < "$SDB/github-token.txt")
  if [ -z "$TOKEN" ]; then
    log "  falta: token do github (gh auth token > $PEND/github-token.txt e rode de novo)"
    return 1
  fi
  if have git; then
    T=$PEND/.caixa-push
    rm -rf "$T"
    if git clone -q --depth 1 "https://x-access-token:$TOKEN@github.com/$REPO.git" "$T" 2>/dev/null; then
      rm -rf "$T/CAIXA_$TS"
      cp -R "$OUT" "$T/"
      if ( cd "$T" && git add -A && git -c user.email=kit@caixa-preta -c user.name=caixa commit -qm "caixa: CAIXA_$TS" && git push -q origin HEAD ); then
        PUSH_URL=https://github.com/$REPO/tree/main/CAIXA_$TS
        log "  ok: github $PUSH_URL"
        rm -rf "$T"
        return 0
      fi
      log "  falta: git push falhou"
    else
      log "  falta: clone falhou (repo $REPO existe? token com scope repo?)"
    fi
    rm -rf "$T"
  fi
  if have curl; then
    RID=$(curl -s -X POST -H "Authorization: Bearer $TOKEN" -H "Accept: application/vnd.github+json" "https://api.github.com/repos/$REPO/releases" -d "{\"tag_name\":\"caixa-$TS\",\"name\":\"caixa $TS\"}" | grep -o '"id": *[0-9]*' | head -1 | grep -o '[0-9]*')
    if [ -n "$RID" ] && [ -f "$TGZ" ]; then
      curl -s -X POST -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/gzip" --data-binary "@$TGZ" "https://uploads.github.com/repos/$REPO/releases/$RID/assets?name=$(basename "$TGZ")" > "$OUT/upload.json" 2>&1
      curl -s -X POST -H "Authorization: Bearer $TOKEN" -H "Content-Type: text/plain" --data-binary "@$OUT/MANIFESTO.txt" "https://uploads.github.com/repos/$REPO/releases/$RID/assets?name=MANIFESTO.txt" >> "$OUT/upload.json" 2>&1
      PUSH_URL=https://github.com/$REPO/releases/tag/caixa-$TS
      log "  ok: github (release) $PUSH_URL"
      return 0
    fi
    log "  falta: release/asset do github falhou (veja upload.json)"
    return 1
  fi
  log "  falta: git nem curl (sem como subir no github)"
  return 1
}

scp_try(){
  have scp || { log "  falta: scp ausente"; return 1; }
  SCP_DEST=${SCP_ARG:-caio@mac-a.local:}
  ID=""
  [ -f "$PEND/id_caixa" ] && ID="-i $PEND/id_caixa"
  # shellcheck disable=SC2086
  if scp $ID -o ConnectTimeout=8 -o BatchMode=yes -o StrictHostKeyChecking=accept-new "$TGZ" "$SCP_DEST" 2>/dev/null; then
    PUSH_URL="scp:$SCP_DEST$(basename "$TGZ")"
    log "  ok: scp $PUSH_URL"
    return 0
  fi
  log "  falta: scp para $SCP_DEST falhou (rede/chave id_caixa/sem BatchMode)"
  return 1
}

if [ "$NOPUSH" != 1 ]; then
  log "== 8. destino =="
  HC_BASE=${HC_URL_ARG:-https://habeas.courses}
  HC_BASE=${HC_BASE%/}
  HC_TOKEN=$HCTOKEN_ARG
  [ -z "$HC_TOKEN" ] && [ -f "$PEND/caixa-token.txt" ] && HC_TOKEN=$(tr -d ' \r\n' < "$PEND/caixa-token.txt")
  [ -z "$HC_TOKEN" ] && [ -n "${CAIXA_TOKEN:-}" ] && HC_TOKEN=$CAIXA_TOKEN
  [ -z "$HC_TOKEN" ] && HC_TOKEN=$HC_TOKEN_DEFAULT
  if [ -f "$TGZ" ]; then
    habeas_try && DEST_USED=habeas
  else
    log "  falta: $TGZ ausente (tar falhou acima) — pulando habeas"
  fi
  [ -n "$DEST_USED" ] || { github_try && DEST_USED=github; }
  [ -n "$DEST_USED" ] || { scp_try && DEST_USED=scp; }
  [ -n "$DEST_USED" ] || log "  falta: nenhum destino funcionou (habeas/github/scp) — ficou só no pendrive"
  {
    echo "destino: ${DEST_USED:-pendrive}"
    echo "link: ${PUSH_URL:-(nenhum)}"
  } > "$PEND/.caixa-destino" 2>/dev/null
fi

# ---------- resumo final ----------
say "=================================================="
case "$DEST_USED" in
  habeas) say "SUBIU NO HABEAS: $PUSH_URL" ;;
  github) say "SUBIU NO GITHUB: $PUSH_URL" ;;
  scp) say "COPIADO POR SCP: $PUSH_URL" ;;
  *)
    if [ "$NOPUSH" = 1 ]; then
      say "--no-push: ficou só no pendrive"
    else
      say "NÃO SUBIU (habeas/github/scp falharam) — ficou só no pendrive"
    fi
    ;;
esac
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
