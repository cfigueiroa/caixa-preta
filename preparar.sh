#!/bin/sh
# preparar.sh — roda no MAC, uma vez, com o pendrive FAT32 encaixado.
# Renomeia o volume para CAIXA (o udev casa com o rótulo) e grava o kit da
# coleta em LF: coleta.sh, auto.sh, caixa-udev.rules, ssl-hook.js, root.sh,
# root/ (dirty cow),
# github-token.txt, authorized_keys.caixa, id_caixa, caixa-token.txt e
# tailscale-authkey.txt (os quatro últimos servem o --shell e a cadeia de
# upload do coleta.sh — quem rodar na caixa não precisa ter GitHub).
#   sh preparar.sh                  (acha o FAT32 em /Volumes)
#   sh preparar.sh /Volumes/MYUSB   (força)
REPO=cfigueiroa/caixa-preta
BASE="https://raw.githubusercontent.com/$REPO/main"
CAIXA_TOKEN_DEFAULT=c5569914b09edaec54d563d66717b460
# CDPATH= é prefixo de atribuição (shellcheck SC1007)
# shellcheck disable=SC1007
HERE=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd) || HERE=.
DEST=$1

# 1. acha o pendrive FAT32 (fallback: qualquer volume gravável)
if [ -z "$DEST" ]; then
  for d in /Volumes/*/; do
    [ -d "$d" ] || continue
    info=$(diskutil info "$d" 2>/dev/null)
    case "$info" in *FAT*|*fat*) DEST=${d%/}; break ;; esac
  done
fi
if [ -z "$DEST" ]; then
  for d in /Volumes/*/; do [ -w "$d" ] && { DEST=${d%/}; break; }; done
fi
[ -n "$DEST" ] || { echo "PENDRIVE NÃO ACHADO em /Volumes (encaixe o FAT32)"; exit 1; }
DEST=${DEST%/}

# 2. renomeia o volume para CAIXA; se falhar, avisa e segue com o nome atual
NAME=$(basename "$DEST")
if [ "$NAME" != CAIXA ]; then
  if diskutil rename "$DEST" CAIXA >/dev/null 2>&1; then
    NAME=CAIXA
    DEST=/Volumes/CAIXA
    echo "volume renomeado: CAIXA ($DEST)"
  else
    echo "AVISO: diskutil rename falhou; sigo com $NAME"
    echo "      (renomeie o volume para CAIXA à mão para o modo automático funcionar)"
  fi
fi

# 3. grava o kit (cópia local; fallback curl do repo público). Os .md vão junto
# para o aparelho/agente (Codex, Claude) ler AGENTS.md e LEIA-ME.md no pendrive.
put(){ # $1 = nome do arquivo
  if [ -f "$HERE/$1" ]; then
    cat "$HERE/$1" > "$DEST/$1" || { echo "  FALHOU: $DEST/$1"; return 1; }
  else
    curl -fsSL "$BASE/$1" -o "$DEST/$1" || { echo "  FALHOU: $1 (nem local nem $BASE)"; return 1; }
  fi
  chmod +x "$DEST/$1" 2>/dev/null
  echo "  gravado: $DEST/$1 ($(wc -c < "$DEST/$1") bytes, LF)"
}
for f in coleta.sh auto.sh caixa-udev.rules ssl-hook.js root.sh AGENTS.md CLAUDE.md LEIA-ME.md PROMPT.md README.md; do put "$f"; done
mkdir -p "$DEST/root"
for f in root/dirtyc0w-aarch64 root/dirtyc0w.c; do put "$f"; done

# 4. token do GitHub (gh auth token) — fallback se habeas e scp falharem
if command -v gh >/dev/null 2>&1; then
  gh auth token > "$DEST/github-token.txt" 2>/dev/null
  if [ -s "$DEST/github-token.txt" ]; then
    echo "  gravado: $DEST/github-token.txt"
  else
    echo "AVISO: token vazio (gh auth login) — sem github como fallback"
  fi
else
  echo "AVISO: gh ausente — github-token.txt sem token; sem github como fallback"
fi

# 5. authorized_keys.caixa (chave pública desta casa para --shell abrir entrada na caixa)
PUB=""
for k in "$HOME/.ssh/id_ed25519.pub" "$HOME/.ssh/id_rsa.pub"; do
  [ -f "$k" ] && { PUB=$k; break; }
done
if [ -n "$PUB" ]; then
  cp "$PUB" "$DEST/authorized_keys.caixa" && echo "  gravado: $DEST/authorized_keys.caixa (de $PUB)"
else
  echo "AVISO: nenhuma chave pública em ~/.ssh (id_ed25519.pub/id_rsa.pub) — authorized_keys.caixa não gravado"
fi

# 6. id_caixa (chave para a caixa mandar scp de volta pra casa, autorizada neste Mac)
if [ ! -f "$HOME/.ssh/id_caixa" ] && command -v ssh-keygen >/dev/null 2>&1; then
  ssh-keygen -t ed25519 -f "$HOME/.ssh/id_caixa" -N '' -q
fi
if [ -f "$HOME/.ssh/id_caixa.pub" ]; then
  mkdir -p "$HOME/.ssh" && chmod 700 "$HOME/.ssh"
  grep -qF "$(cat "$HOME/.ssh/id_caixa.pub")" "$HOME/.ssh/authorized_keys" 2>/dev/null \
    || cat "$HOME/.ssh/id_caixa.pub" >> "$HOME/.ssh/authorized_keys"
  cp "$HOME/.ssh/id_caixa" "$DEST/id_caixa" && chmod 600 "$DEST/id_caixa" 2>/dev/null
  echo "  gravado: $DEST/id_caixa (autorizada em ~/.ssh/authorized_keys deste Mac)"
else
  echo "AVISO: sem id_caixa (ssh-keygen ausente?) — scp de volta pra casa fica sem chave"
fi

# 7. caixa-token.txt (token do habeas; default documentado no README do campus)
CAIXA_TOKEN_VAL=${CAIXA_TOKEN:-$CAIXA_TOKEN_DEFAULT}
echo "$CAIXA_TOKEN_VAL" > "$DEST/caixa-token.txt"
echo "  gravado: $DEST/caixa-token.txt"

# 8. tailscale-authkey.txt (se a casa tiver uma chave pronta; senão cloudflared cobre)
TSKEY=""
for f in "$HOME/atrio/tailscale-authkey.txt" "$HOME/.segredos/tailscale-authkey.txt"; do
  [ -f "$f" ] && { TSKEY=$(cat "$f"); break; }
done
if [ -n "$TSKEY" ]; then
  echo "$TSKEY" > "$DEST/tailscale-authkey.txt"
  echo "  gravado: $DEST/tailscale-authkey.txt"
else
  : > "$DEST/tailscale-authkey.txt"
  echo "AVISO: tailscale-authkey.txt vazio (sem ~/atrio ou ~/.segredos) — --shell cai para cloudflared"
fi

sync 2>/dev/null

echo ""
echo "PRONTO. Kit em $DEST"
echo ""
echo "Comandos do operador (quem roda na caixa não precisa ter GitHub):"
echo "  1) sh preparar.sh                                  (neste Mac; já feito)"
echo "  2) sh /media/\$USER/$NAME/coleta.sh --instalar      (na caixa, uma vez)"
echo "  3) sh /media/\$USER/$NAME/coleta.sh                 (na caixa, coleta e sobe)"
echo "  opcional: sh /media/\$USER/$NAME/coleta.sh --shell  (abre acesso remoto pra casa entrar)"
echo ""
echo "Modo automático: depois do passo 2, plugou o CAIXA = coleta sozinha;"
echo "espere o CAIXA-PRONTO.txt na raiz do pendrive (data, usuário, resultado, tar, destino, link)."
echo "Android: sh /storage/XXXX-XXXX/coleta.sh (troque XXXX-XXXX)"
echo "Sem pendrive de script (Ubuntu): curl -fsSL $BASE/coleta.sh | sh"
