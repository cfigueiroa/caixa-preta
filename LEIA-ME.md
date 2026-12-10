# Kit de coleta em pendrive

Roda em Ubuntu e Android TV. So precisa de `sh` (dash/toybox); nada instala
sozinho. O que ele pega esta em `coleta.sh` (topo do arquivo: alvos, opcoes).
Quem roda na caixa nao precisa ter GitHub nem conta nenhuma: o kit sobe o
resultado sozinho (veja secao 5).

## 1. Preparar o pendrive (num computador com o kit)

Pendrive FAT32 encaixado. Com o repo clonado (ou `preparar.sh` baixado):

```
sh preparar.sh                  # acha o FAT32 em /Volumes (Linux: /media, /run/media, /mnt)
sh preparar.sh /caminho/do/pendrive
```

O que faz: renomeia o volume para `CAIXA` (o modo automatico casa com o rotulo),
grava `coleta.sh`, `auto.sh`, `caixa-udev.rules`, `ssl-hook.js`,
`github-token.txt` (`gh auth token`; so usado se o resto falhar),
`authorized_keys.caixa` (chave publica desta casa, para o `--shell` deixar
entrar), `id_caixa` (chave privada para a caixa mandar `scp` de volta pra casa;
ja fica autorizada em `~/.ssh/authorized_keys` deste Mac), `caixa-token.txt`
(token do habeas.courses) e `tailscale-authkey.txt` (se a casa tiver uma
chave pronta; sem ela o `--shell` usa `cloudflared`).

## 2. Na caixa (pendrive encaixado)

**Abra o app primeiro** (deixe na home ~1 min): com o app vivo ele reescreve
`slb`/`Properties`/`Documents` e o cache de imagens. Ou rode com `--app`,
que abre o app sozinho e espera 20 s antes de coletar. — 3 comandos

```
sh /media/$USER/CAIXA/coleta.sh --instalar   # uma vez: liga o modo automatico
sh /media/$USER/CAIXA/coleta.sh              # coleta e sobe sozinho
sh /media/$USER/CAIXA/coleta.sh --shell      # opcional: abre root + shell pra casa entrar
```

`--instalar` copia `auto.sh` para `/usr/local/lib/caixa`, grava
`/etc/udev/rules.d/99-caixa.rules` e recarrega o udev (usa `sudo` se houver).
Sem `--instalar`/sudo/udev: `sh /media/$USER/CAIXA/auto.sh` na mao — espera ate
30 s a montagem, coleta, grava `CAIXA-PRONTO.txt` e tenta ejetar o pendrive.

Android: `sh /storage/XXXX-XXXX/coleta.sh` (troque `XXXX-XXXX`).

## 3. Modo automatico

Depois do `--instalar`: **plugou o CAIXA = coleta sozinha** (udev casa
`ENV{ID_FS_LABEL}=="CAIXA"` e dispara `/usr/local/lib/caixa/auto.sh`). Espere o
`CAIXA-PRONTO.txt` na raiz do pendrive: data, usuario, resultado, destino
(habeas/github/scp/pendrive), link e caminho do `.tar.gz`. Para rodar de novo:
apague o `CAIXA-PRONTO.txt` e replugue.

## 4. O que a coleta pega

- Segredos do app: `.properties`/`.config` e o `sdcard/` do aparelho.
- Pacotes-alvo (`PKG`/`PKG2` no topo de `coleta.sh`): `Android/data`, `obb`,
  `/data/data` (com root); no Ubuntu procura em `/home /var /data /mnt /opt
  /usr/lib/android*` e nos dispositivos `adb`.
- Sistema: `getprop`, `dumpsys package`, `logcat -b all`, `settings list`,
  `pm path`, rede, `uname`, os-release, `df`, `free`, `ps`, `docker ps`, `adb version`.
- APKs dos alvos, `MANIFESTO.txt` (sha256 → shasum → md5) e `CAIXA_<data>.tar.gz`.
- Opcoes: `--no-push` (fica so no pendrive), `--token=X` (github),
  `--url=X`/`--hc-token=X` (habeas), `--scp=user@host:` (scp), `--frida`
  (tambem grava o TLS em claro do portal: `portal-ssl.txt`, via `ssl-hook.js`),
  `--heap` (root para smaps), `--shell` (root + shell pra casa entrar),
  `/caminho` do pendrive. O que faltar vira linha `falta:` no `00-log.txt`.

## 5. Subir o resultado (sem precisar de GitHub)

Tenta, na ordem, a primeira que funcionar:

1. **habeas.courses**: `POST` do `.tar.gz` com `caixa-token.txt` do pendrive
   (ou o default documentado no README do campus). Arquivo grande (>100 MB):
   sobe em partes de 50 MB sozinho.
2. **GitHub**: com `github-token.txt`/`gh auth token`, clona este repo e faz
   push; sem `git`, sobe como release com o `.tar.gz` e o `MANIFESTO.txt`.
3. **scp**: copia pro Mac de casa (`caio@mac-a.local:` por padrao, ou
   `--scp=`) usando a chave `id_caixa` do pendrive.
4. **pendrive**: se nada subiu, o `.tar.gz` e o `MANIFESTO.txt` ficam so ai.

O destino usado e o link aparecem no resumo final, em `00-log.txt` e no
`CAIXA-PRONTO.txt`.

## 6. `--shell`: deixar a casa entrar na caixa

`sh coleta.sh --shell` abre root + shell remoto sem precisar do operador saber
comando nenhum. Ubuntu: instala `openssh-server` se faltar, autoriza a chave
`authorized_keys.caixa` do pendrive, liga o `ssh`, garante `sudo` sem senha e
abre um tunel (`tailscale` com a chave do pendrive, ou `cloudflared` se nao
tiver tailscale). Android: confirma `su`/`pidof` e documenta o acesso por
`adb shell` + `su`. O resultado fica em `CAIXA-SHELL.txt` na raiz do
pendrive: hostname, IP, usuario, porta e o `ssh` pronto para copiar e colar.

## 7. Com agentes (opcional)

Se a caixa tem Claude Code (`npm i -g @anthropic-ai/claude-code`), abra `claude`
no diretorio do pendrive e cole o conteudo de `PROMPT.md`. O agente le este
LEIA-ME, roda a instalacao e a coleta, confere o manifesto, o `CAIXA-PRONTO.txt`
e o `CAIXA-SHELL.txt`, e informa o link do destino, o caminho do `.tar.gz` e
as linhas `falta:`.
