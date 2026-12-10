#!/bin/sh
# auto.sh — roda a coleta quando o pendrive CAIXA é plugado.
# Dispara pelo udev (99-caixa.rules) com o devname, ou à mão:
#   sh /media/$USER/CAIXA/auto.sh
# Espera até 30 s o ponto de montagem, roda coleta.sh, faz sync, grava
# CAIXA-PRONTO.txt na raiz do pendrive e tenta desligar/ejetar o pendrive.
# Para rodar de novo: apague CAIXA-PRONTO.txt e replugue (ou chame à mão).

LABEL=CAIXA
DEV=$1
MNT=""
i=0

# 1. espera até 30 s a montagem aparecer (CAIXA_MNT pula a espera: teste/manual)
if [ -n "${CAIXA_MNT:-}" ] && [ -f "$CAIXA_MNT/coleta.sh" ]; then
  MNT=$CAIXA_MNT
fi
while [ -z "$MNT" ] && [ "$i" -lt 30 ]; do
  for d in /media/*/"$LABEL" /media/"$USER"/"$LABEL" /media/"$LABEL" /run/media/*/"$LABEL" /run/media/"$USER"/"$LABEL" /mnt/"$LABEL"; do
    if [ -f "$d/coleta.sh" ]; then MNT=$d; break; fi
  done
  if [ -z "$MNT" ] && [ -n "$DEV" ] && command -v findmnt >/dev/null 2>&1; then
    t=$(findmnt -n -o TARGET -S "$DEV" 2>/dev/null)
    if [ -n "$t" ] && [ -f "$t/coleta.sh" ]; then MNT=$t; fi
  fi
  [ -n "$MNT" ] && break
  i=$((i+1))
  sleep 1
done

if [ -z "$MNT" ]; then
  echo "CAIXA: montagem não apareceu em 30 s (dev=${DEV:-?}) — nada a coletar"
  exit 1
fi

LOG=$MNT/CAIXA-AUTO.log
echo "[$(date '+%Y-%m-%d %H:%M:%S')] montagem: $MNT" >> "$LOG"

# 2. já rodou? (evita loop com eventos change do udev)
if [ -f "$MNT/CAIXA-PRONTO.txt" ]; then
  echo "CAIXA: CAIXA-PRONTO.txt já existe em $MNT — apague-o para rodar de novo" | tee -a "$LOG"
  exit 0
fi

# 3. coleta (log no pendrive + espelho no terminal/journal)
echo "[$(date '+%Y-%m-%d %H:%M:%S')] coletando..." >> "$LOG"
sh "$MNT/coleta.sh" "$MNT" > "$MNT/CAIXA-COLETA.out" 2>&1
RC=$?
cat "$MNT/CAIXA-COLETA.out" >> "$LOG" 2>/dev/null
tail -40 "$MNT/CAIXA-COLETA.out" 2>/dev/null

# 4. sync + CAIXA-PRONTO.txt (antes do power-off)
command -v sync >/dev/null 2>&1 && sync
TGZ=$(ls -t "$MNT"/CAIXA_*.tar.gz 2>/dev/null | head -1)
USER_NAME=$(id -un 2>/dev/null || echo "${USER:-?}")
if [ "$RC" = 0 ]; then RESULT=ok; else RESULT="erro (rc=$RC)"; fi
DESTINO_LINE=""
LINK_LINE=""
if [ -f "$MNT/.caixa-destino" ]; then
  DESTINO_LINE=$(sed -n '1p' "$MNT/.caixa-destino")
  LINK_LINE=$(sed -n '2p' "$MNT/.caixa-destino")
fi
{
  echo "data: $(date '+%Y-%m-%d %H:%M:%S %z')"
  echo "usuario: $USER_NAME"
  echo "resultado: $RESULT"
  echo "tar: ${TGZ:-nenhum}"
  [ -n "$DESTINO_LINE" ] && echo "$DESTINO_LINE"
  [ -n "$LINK_LINE" ] && echo "$LINK_LINE"
  echo "log: $MNT/CAIXA-AUTO.log"
} > "$MNT/CAIXA-PRONTO.txt" 2>/dev/null
rm -f "$MNT/.caixa-destino" 2>/dev/null
command -v sync >/dev/null 2>&1 && sync

# 5. desliga/ejeta o pendrive (/dev/sdb1 -> /dev/sdb)
BASEDEV=$DEV
case "$DEV" in *[0-9]) BASEDEV=${DEV%[0-9]} ;; esac
if [ -n "$BASEDEV" ]; then
  if command -v udisksctl >/dev/null 2>&1; then
    udisksctl power-off -b "$BASEDEV" >> "$LOG" 2>&1 || udisksctl eject -b "$DEV" >> "$LOG" 2>&1
  elif command -v eject >/dev/null 2>&1; then
    eject "$DEV" >> "$LOG" 2>&1
  else
    echo "falta: udisksctl/eject (pendrive não ejeta sozinho)" >> "$LOG"
  fi
fi
exit $RC
