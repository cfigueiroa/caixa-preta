# Caixa preta — o APK (v1.5)

O app do kit na TV Box: **abriu, faz tudo**. Pede permissão, tenta root,
abre o shell HTTP na porta 2222, grava `CAIXA-SHELL.txt`, roda a coleta e sobe
o `CAIXA_<data>.tar.gz` para o habeas.courses, manda o sinal de vida
(`CAIXA-STATUS-*.json`) a cada 5 min e fica ouvindo comandos da casa pela
caixa de entrada (`CAIXA-CMD.txt` → `CAIXA-OUT-*.txt`). Java puro, tema do
sistema, Android 5 em diante (a caixa real é Android 7.1.2; o alvo de
compilação é API 29 para a escrita na raiz funcionar até o Android 14).

## Instalar na TV Box

1. **Pelo navegador da TV**: abra
   <https://habeas.courses/api/box/caixa-preta.apk>, baixe e abra o arquivo
   (conceda "instalar apps desconhecidos" se perguntar).
2. **Por cabo (adb)**:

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
   roda o mesmo e grava na coleta.
3. **Shell :2222**: sobe o servidor HTTP e grava `CAIXA-SHELL.txt` (e
   `CAIXA-STATUS.json`) em `/storage/emulated/0/` e na pasta do app como
   reserva, com data, `ip:porta`, PID e o status.
4. **Coleta**: roda `coleta.sh <pasta> --app` e sobe o `.tar.gz` em partes de
   8 MB para o habeas (GitHub com `github-token.txt` se o habeas falhar).
   Antes, copia de `/storage/emulated/0` para a pasta de trabalho o
   `CAIXA-SHELL.txt`, a `.properties` e os tokens.
5. **Beacon**: `POST CAIXA-STATUS-<ip>.json` para o habeas (também a cada
   5 min e depois de root/coleta/auto-update). Falha vira linha no log.
6. **Poll**: a cada 30 s lê `CAIXA-CMD.txt` no habeas (abaixo).
7. **Auto-update**: a cada hora compara o `versionCode` do
   `caixa-preta.apk` no habeas com o instalado. Maior: baixa e instala
   (`su -c pm install -r -g` e relança; sem root, abre o instalador — um
   toque). Botão **Atualizar app** faz o mesmo na hora.

Botão **Rodar tudo agora** reexecuta o ciclo (2 a 5). `adb shell am start -n
com.figueiroa.caixapreta/.MainActivity --ez tudo true` também.

## Como a casa manda comando (sem LAN)

```sh
# mandar: sobrescreve CAIXA-CMD.txt
curl -X POST https://habeas.courses/api/box/upload \
  -H "x-caixa-token: c5569914b09edaec54d563d66717b460" \
  -H "x-caixa-name: CAIXA-CMD.txt" \
  --data 'id; getprop ro.serialno'
# esperar ≤ 60 s e ler a saída
curl -s https://habeas.courses/api/box            # aparece CAIXA-OUT-<ts>.txt
curl -s https://habeas.courses/api/box/CAIXA-OUT-20261210_225856.txt
```

O `CAIXA-OUT-*.txt` traz `# ts:`, `# sha256[0..8]:`, o comando e a saída
(stdout+stderr). Depois a caixa escreve `CAIXA-CMD.txt` =
`done:<ts>:<sha>` — o próximo comando é só sobrescrever de novo. Cada linha
roda com `sh -c` (ou `su -c` quando há root).

## Acesso remoto na LAN (porta 2222)

```sh
curl http://IP_DA_BOX:2222/status        # JSON: su, IP, modelo, kit, permissões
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
- **Atualizar app**: baixa o APK novo e instala por cima (item 7).
- **Rodar tudo agora**: o ciclo da abertura.
- **Copiar status**: o JSON do beacon na área de transferência.
- **Todos os arquivos** (API ≥ 30): aparece enquanto faltar a permissão.
- **Terminal**: campo de comando + saída (`sh -c`, `su -c` com root);
  setas para cima/baixo percorrem o histórico.

O status no topo mostra: `ip:porta` do shell, su, IP, modelo, Android,
versão do kit, última coleta/envio e o estado das permissões. O log ao vivo
mostra todas as fases (permissões → root → shell → coleta → envio → poll).

## Reconstruir o APK

No repo (JDK 17+):

```sh
sh apk/build.sh   # gera assets/kit da raiz (inclui root.sh e dirtyc0w-aarch64), gradlew assembleRelease, apk/dist/caixa-preta.apk
```

Assina com `apk/keystore.jks` (alias `caixa`, senha em `apk/keystore.properties`).