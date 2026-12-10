# Kit de coleta em pendrive

Roda em Ubuntu e Android TV. So precisa de `sh` (dash/toybox); nada instala
sozinho. O que ele pega esta em `coleta.sh` (topo do arquivo: alvos, opcoes).

## 1. Preparar o pendrive (num computador com o kit)

Pendrive FAT32 encaixado. Com o repo clonado (ou `preparar.sh` baixado):

```
sh preparar.sh                  # acha o FAT32 em /Volumes (Linux: /media, /run/media, /mnt)
sh preparar.sh /caminho/do/pendrive
```

O que faz: renomeia o volume para `CAIXA` (o modo automatico casa com o rotulo),
grava `coleta.sh`, `auto.sh`, `caixa-udev.rules`, `ssl-hook.js` e `github-token.txt`
(`gh auth token`; sem `gh`, o token fica vazio e a coleta fica so no pendrive).

## 2. Na caixa (pendrive encaixado)

```
sh /media/$USER/CAIXA/coleta.sh --instalar   # uma vez: liga o modo automatico
sh /media/$USER/CAIXA/coleta.sh              # coleta agora
```

`--instalar` copia `auto.sh` para `/usr/local/lib/caixa`, grava
`/etc/udev/rules.d/99-caixa.rules` e recarrega o udev (usa `sudo` se houver).
Sem `--instalar`/sudo/udev: `sh /media/$USER/CAIXA/auto.sh` na mao — espera ate
30 s a montagem, coleta, grava `CAIXA-PRONTO.txt` e tenta ejetar o pendrive.

Android: `sh /storage/XXXX-XXXX/coleta.sh` (troque `XXXX-XXXX`).

## 3. Modo automatico

Depois do `--instalar`: **plugou o CAIXA = coleta sozinha** (udev casa
`ENV{ID_FS_LABEL}=="CAIXA"` e dispara `/usr/local/lib/caixa/auto.sh`). Espere o
`CAIXA-PRONTO.txt` na raiz do pendrive: data, usuario, resultado e caminho do
`.tar.gz`. Para rodar de novo: apague o `CAIXA-PRONTO.txt` e replugue.

## 4. O que a coleta pega

- Segredos do app: `.properties`/`.config` e o `sdcard/` do aparelho.
- Pacotes-alvo (`PKG`/`PKG2` no topo de `coleta.sh`): `Android/data`, `obb`,
  `/data/data` (com root); no Ubuntu procura em `/home /var /data /mnt /opt
  /usr/lib/android*` e nos dispositivos `adb`.
- Sistema: `getprop`, `dumpsys package`, `logcat -b all`, `settings list`,
  `pm path`, rede, `uname`, os-release, `df`, `free`, `ps`, `docker ps`, `adb version`.
- APKs dos alvos, `MANIFESTO.txt` (sha256 → shasum → md5) e `CAIXA_<data>.tar.gz`.
- Opcoes: `--no-push`, `--token=X`, `--frida` (tambem grava o TLS em claro do
  portal: `portal-ssl.txt`, via `ssl-hook.js`), `--heap` (root para smaps),
  `/caminho` do pendrive. O que faltar vira linha `falta:` no `00-log.txt`.

## 5. Subir o resultado

Com `github-token.txt` (ou `gh auth token`): clona este repo, copia
`CAIXA_<data>/` e faz push; sem `git`, sobe como release com o `.tar.gz` e o
`MANIFESTO.txt` anexados. Sem token: fica so no pendrive.

## 6. Com agentes (opcional)

Se a caixa tem Claude Code (`npm i -g @anthropic-ai/claude-code`), abra `claude`
no diretorio do pendrive e cole o conteudo de `PROMPT.md`. O agente le este
LEIA-ME, roda a instalacao e a coleta, confere o manifesto e o `CAIXA-PRONTO.txt`,
sobe com o token se existir e informa o caminho do `.tar.gz` e as linhas `falta:`.
