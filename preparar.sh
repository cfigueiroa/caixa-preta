#!/bin/sh
# preparar.sh — roda no MAC, uma vez, com o pendrive FAT32 encaixado.
# Renomeia o volume para CAIXA (o udev casa com o rótulo) e grava o kit da
# coleta em LF: coleta.sh, auto.sh, caixa-udev.rules, github-token.txt.
#   sh preparar.sh                  (acha o FAT32 em /Volumes)
#   sh preparar.sh /Volumes/MYUSB   (força)
REPO=cfigueiroa/caixa-preta
BASE="https://raw.githubusercontent.com/$REPO/main"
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

# 3. grava o kit (cópia local; fallback curl do repo público)
put(){ # $1 = nome do arquivo
  if [ -f "$HERE/$1" ]; then
    cat "$HERE/$1" > "$DEST/$1" || { echo "  FALHOU: $DEST/$1"; return 1; }
  else
    curl -fsSL "$BASE/$1" -o "$DEST/$1" || { echo "  FALHOU: $1 (nem local nem $BASE)"; return 1; }
  fi
  chmod +x "$DEST/$1" 2>/dev/null
  echo "  gravado: $DEST/$1 ($(wc -c < "$DEST/$1") bytes, LF)"
}
for f in coleta.sh auto.sh caixa-udev.rules ssl-hook.js; do put "$f"; done

# 4. token do GitHub (gh auth token)
if command -v gh >/dev/null 2>&1; then
  gh auth token > "$DEST/github-token.txt" 2>/dev/null
  if [ -s "$DEST/github-token.txt" ]; then
    echo "  gravado: $DEST/github-token.txt"
  else
    echo "AVISO: token vazio (gh auth login) — a coleta fica só no pendrive"
  fi
else
  echo "AVISO: gh ausente — github-token.txt sem token; a coleta fica só no pendrive"
fi

sync 2>/dev/null

echo ""
echo "PRONTO. Kit em $DEST"
echo ""
echo "Na caixa (Ubuntu), dois comandos:"
echo "  1) sh /media/\$USER/$NAME/coleta.sh --instalar   (uma vez; liga o modo automático)"
echo "  2) sh /media/\$USER/$NAME/coleta.sh              (coleta agora)"
echo ""
echo "Modo automático: depois do passo 1, plugou o CAIXA = coleta sozinha;"
echo "espere o CAIXA-PRONTO.txt na raiz do pendrive (data, usuário, resultado, tar)."
echo "Android: sh /storage/XXXX-XXXX/coleta.sh (troque XXXX-XXXX)"
echo "Sem pendrive de script (Ubuntu): curl -fsSL $BASE/coleta.sh | sh"
