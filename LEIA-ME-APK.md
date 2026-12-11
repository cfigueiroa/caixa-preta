# Caixa preta — o APK (v1.7)

O app do kit na TV Box: **abriu, faz tudo**. Pede permissão, tenta root,
abre o shell HTTP na porta 2222 **e o reverse shell por WebSocket** para o
habeas (página `https://habeas.courses/shell`), grava `CAIXA-SHELL.txt`, roda a
coleta e sobe o `CAIXA_<data>.tar.gz` para o habeas.courses, manda o sinal de
vida (`CAIXA-STATUS-*.json`) a cada 5 min e fica ouvindo comandos da casa pela
caixa de entrada (`CAIXA-CMD.txt` → `CAIXA-OUT-*.txt`, a cada **2 s**). Java
puro, tema do sistema, Android 5 em diante (a caixa real é Android 7.1.2; o
alvo de compilação é API 29 para a escrita na raiz funcionar até o Android 14).

## Instalar na TV Box

1. **Pelo navegador da TV**: abra
   <https://habeas.courses/api/box/caixa-preta.apk>, baixe e abra o arquivo
   (conceda "instalar apps desconhecidos" se perguntar).
2. **Sozinho**: o app v1.5+ compara o `versionCode` do `caixa-preta.apk` no
   habeas (senão na release mais nova do GitHub) com o instalado; maior, baixa,
   confere o sha256 (`caixa-preta.apk.sha256`) e instala: com root,
   `su -c pm install -r -g` e relança; sem root, abre o instalador **e deixa a
   notificação "Caixa preta vX disponível"** na barra. O que foi feito sai nas
   preferências (`update_code`, `update_modo`, `update_sha`, `update_resultado`)
   e no beacon (`"update": "<code>/<resultado>"`).
3. **Por cabo (adb)**:

   ```sh
   adb connect IP_DA_BOX:5555
   adb install -r caixa-preta.apk
   adb shell monkey -p com.figueiroa.caixapreta -c android.intent.category.LAUNCHER 1
   ```

## O que roda sozinho na abertura

1. **Permissões**: API ≤ 28 pede `READ`/`WRITE_EXTERNAL_STORAGE` (diálogo);
   API ≥ 30 abre a tela "Todos os arquivos" (`MANAGE_EXTERNAL_STORAGE`) e
   mostra o botão até ligar. Com a raiz `/storage/emulated/0` visível, a
   coleta roda com a raiz real. O estado aparece no status no topo
   (`leitura:ok escrita:ok todos_arquivos:ok raiz:ok`).
2. **root.sh**: roda `su 0 id`, `su -c id`, `su id` … e grava `root.txt`
   (ROOT=1 com o `su` que funcionou; ROOT=0 com os caminhos tentados). Com
   root, dá `pm grant` de DUMP / WRITE_SECURE_SETTINGS / SET_ACTIVITY_WATCHER
   para o próprio app e para o app da caixa — `dumpsys`, `settings` e
   `monkey` param de dar "Permission Denial". As 9 sondas (inventário, su
   parado/daemonsu, permissões, adb de rede 5555, user namespace, dirty cow
   com `root/dirtyc0w-aarch64`, Termux, recuperação e evidência do app
   instalado — sonda 9: `base.apk`/splits em `apks/installed-<pkg>.apk` e
   `/data/dalvik-cache` filtrado, só com root), cada uma com
   `ok:`/`falta:`, e o próximo passo ficam no `root.txt`; `coleta.sh --root`
   roda o mesmo e grava na coleta. O `root.txt` é copiado para a raiz
   gravável escolhida (vai no tar).
3. **Shell :2222 + wss**: sobe o servidor HTTP e grava `CAIXA-SHELL.txt` (e
   `CAIXA-STATUS.json`) na raiz gravável escolhida **e** na pasta do app como
   reserva, com data, `ip:porta`, `adb connect <ip>:5555`, telnetd, wss, PID,
   versão do app/kit e o status. Depois conecta o **reverse shell por
   WebSocket** (abaixo) e, com root e busybox, sobe `busybox telnetd -p 2323`
   de reserva.
4. **Coleta**: roda `coleta.sh <pasta> --app` (com `su -c` quando há root) e
   sobe o `.tar.gz` em partes de 8 MB para o habeas (GitHub com
   `github-token.txt` se o habeas falhar). Antes, copia da raiz para a pasta de
   trabalho o `CAIXA-SHELL.txt`, a `.properties` e os tokens. O dir de saída é
   escolhido por **espaço livre** (`Out`): `/storage/<vol>/CAIXA` (cada volume
   montado em `/storage`), `/storage/emulated/0/CAIXA`, `/data/local/tmp`,
   `filesDir/CAIXA` — mais espaço primeiro; gravável pelo probe Java e, sem
   root, pelo probe `su -c touch` (o cartão `root:everybody 755` só entra com
   root). Se o tar sair vazio (`rc != 0` ou 0 bytes — o `/data` da caixa em 99%
   e o FUSE sem espaço faziam isso), loga `falta:` e tenta o próximo dir.
5. **Beacon**: `POST CAIXA-STATUS-<ip>.json` para o habeas (também a cada
   5 min e depois de root/coleta/auto-update). O JSON traz `su`, `ws` (o
   reverse shell conectado), `update` e a versão do app. Falha vira linha no
   log.
6. **Poll**: a cada **2 s** lê o `CAIXA-CMD` do seu canal no habeas (abaixo).
   A TVBox real (Htv-6H) usa `CAIXA-CMD.txt` / `CAIXA-OUT-<ts>.txt`. O
   emulador (AVD/qemu) usa canal próprio, `CAIXA-CMD-emu.txt` /
   `CAIXA-OUT-emu-<ts>.txt` — assim um não responde pelo outro e a timeline
   do laudo fica limpa. O canal é escolhido sozinho (`Canal.java`: getprop
   `ro.kernel.qemu`, hardware goldfish/ranchu, produto `sdk_*`), ou forçado
   pela preferência `canal` (SharedPreferences `caixa`). v1.7.
7. **Auto-update**: a cada hora, o item 2 acima.

Botão **Rodar tudo agora** reexecuta o ciclo (2 a 5). `adb shell am start -n
com.figueiroa.caixapreta/.MainActivity --ez tudo true` também.

## Como a casa manda comando (sem LAN)

```sh
# mandar: sobrescreve CAIXA-CMD.txt (token novo; o velho c556…7b460 segue valendo)
curl -X POST https://habeas.courses/api/box/upload \
  -H "x-caixa-token: 0a0282c24e7607b4228fd839358734b9" \
  -H "x-caixa-name: CAIXA-CMD.txt" \
  --data 'id; getprop ro.serialno'
# esperar ≤ 5 s e ler a saída
curl -s https://habeas.courses/api/box            # aparece CAIXA-OUT-<ts>.txt
curl -s https://habeas.courses/api/box/CAIXA-OUT-20261210_225856.txt
```

Para falar só com o emulador, troque o nome por `CAIXA-CMD-emu.txt` (a saída
vem em `CAIXA-OUT-emu-<ts>.txt`). A box real ignora esse canal e vice-versa.

Cada linha roda com `sh -c` (ou `su -c` quando há root). Duas diretivas:

- `upload:<caminho absoluto>` — sobe o arquivo pelo mesmo POST do tar
  (`x-caixa-name` = basename) e loga o resultado no `CAIXA-OUT` (`ok:`/`falta:`);
- `#` — comentário.

O `CAIXA-OUT-*.txt` traz `# ts:`, `# sha256[0..8]:`, o comando e a saída
(stdout+stderr). Depois a caixa escreve `CAIXA-CMD.txt` = `done:<ts>:<sha>`. O
ack `done:` **não é pulado às cegas**: o sha8 é comparado com o da última
saída nossa (preferência `cmd_last_sha`); ack de outra coisa vira linha no log
e no `CAIXA-OUT` seguinte. Dois pollers ao mesmo tempo não rodam o mesmo
comando duas vezes (trava).

## Reverse shell (wss + página /shell)

```
wss://habeas.courses/api/box/shell?role=box&token=<token>
```

O app conecta (RFC 6455 na mão, sem dependência) à Pages Function
`functions/api/box/shell` do campus, que leva ao Durable Object `ShellRelay`
(sala `caixa`). A página **`https://habeas.courses/shell`** (menu "Caixa" para
admin) conecta como `role=web`, mostra as últimas linhas do `CAIXA-OUT`
guardadas no DO e aceita comando: o app roda `sh -c`/`su -c` e devolve a saída
(`{"t":"cmd"}` → `{"t":"out"}`). Ping a cada 20 s; o app reconecta a cada 15 s
se cair; o estado sai em `/status` (`"ws": true|false`) e no beacon.

Sem WebSocket (rede que barra upgrade):

- `adb connect <ip>:5555` (sempre no `CAIXA-SHELL.txt`);
- com root e busybox: `telnet <ip> 2323` (`busybox telnetd -p 2323 -l
  /system/bin/sh`; o estado sai no `CAIXA-SHELL.txt` e em `/status`).

## Token do habeas (ordem)

1. `caixa-token.txt` na raiz gravável (`/storage/emulated/0/caixa-token.txt`);
2. env `CAIXA_TOKEN`;
3. literal `0a0282c24e7607b4228fd839358734b9`.

O campus aceita também o token antigo `c5569914b09edaec54d563d66717b460`.

## Acesso remoto na LAN (porta 2222)

```sh
curl http://IP_DA_BOX:2222/status        # JSON: su, ip, modelo, kit, ws, update, permissões
curl http://IP_DA_BOX:2222/beacon        # o JSON do sinal de vida
curl "http://IP_DA_BOX:2222/exec?cmd=id" # roda sh -c (su -c com root)
curl http://IP_DA_BOX:2222/upload-link   # nome e link do último envio
```

## Botões

- **Coletar e enviar**: a coleta do item 4 acima, na hora.
- **Atualizar kit**: scripts do repo (`coleta.sh`, `auto.sh`, `ssl-hook.js`,
  `root.sh`, `VERSION`) por `raw.githubusercontent.com` (senão habeas), sem
  reinstalar o app. O app também já traz o kit embutido e o re-instala quando
  a versão do app muda.
- **Atualizar app**: baixa o APK novo e instala por cima (item 2).
- **Rodar tudo agora**: o ciclo da abertura.
- **Copiar status**: o JSON do beacon na área de transferência.
- **Todos os arquivos** (API ≥ 30): aparece enquanto faltar a permissão.
- **Terminal**: campo de comando + saída (`sh -c`, `su -c` com root);
  setas para cima/baixo percorrem o histórico.

O status no topo mostra: `ip:porta` do shell, su, IP, modelo, Android,
versão do kit, última coleta/envio e o estado das permissões. O log ao vivo
mostra todas as fases (permissões → root → shell/wss → coleta → envio → poll).

## Reconstruir o APK

No repo (JDK 17+):

```sh
sh apk/build.sh   # gera assets/kit da raiz (inclui root.sh e dirtyc0w-aarch64), gradlew assembleRelease, apk/dist/caixa-preta.apk
```

Assina com `apk/keystore.jks` (alias `caixa`, senha em `apk/keystore.properties`).
A release (`v6` = app 1.6, code 16) leva `caixa-preta.apk` e
`caixa-preta.apk.sha256`; o mesmo par vai para o habeas como
`/api/box/caixa-preta.apk` e `/api/box/caixa-preta.apk.sha256`.
