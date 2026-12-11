# Caixa preta — o APK

O app do kit na TV Box: coleta os arquivos do aparelho e envia para o
habeas.courses, atualiza o kit pelo repo e abre um terminal e um shell HTTP
na porta 2222. Java puro, tema do sistema, Android 5 em diante (a caixa real
é Android 7.1.2).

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

## O que cada botão faz

- **Coletar e enviar**: roda a coleta do kit (`coleta.sh --app --no-push`,
  embutida no app) na pasta do próprio app e sobe o `CAIXA_<data>.tar.gz`
  para o habeas em partes de 8MB. Sem habeas, tenta o GitHub com o token de
  `github-token.txt`; sem nada, grava `CAIXA_NOPUSH.txt` na pasta da coleta.
  No fim mostra o nome enviado e o link.
- **Atualizar kit**: compara o `VERSION` do repo
  (`raw.githubusercontent.com/cfigueiroa/caixa-preta/main/`, senão habeas)
  com o do app e, se o do repo for maior, baixa os scripts novos
  (`coleta.sh`, `auto.sh`, `ssl-hook.js`) e substitui os locais. Ao abrir,
  o app já checa e avisa se há kit novo.
- **Terminal**: campo de comando + saída (roda `sh -c`, `su -c` quando há
  root). Setas para cima/baixo no campo percorrem o histórico.

O status no topo mostra: su disponível, IP (eth0/wlan0), modelo, Android,
versão do kit e a última coleta/envio.

## Acesso remoto (CAIXA-SHELL.txt)

Com o app aberto, um servidor HTTP sobe na porta **2222** e o app grava
`CAIXA-SHELL.txt` (em `/sdcard/` ou na pasta do app) com data, `ip:porta` e
PID. De qualquer máquina na rede:

```sh
curl http://IP_DA_BOX:2222/status        # JSON: su, IP, modelo, kit...
curl "http://IP_DA_BOX:2222/exec?cmd=id" # roda sh -c (su -c com root)
curl http://IP_DA_BOX:2222/upload-link   # nome e link do último envio
```

## Como o perito usa

1. Instala na box e abre o app (vê o status e a versão do kit).
2. Toca em **Coletar e enviar**; acompanha a saída na tela e o link no fim.
3. Para rodar comando na box de fora: `curl` na porta 2222 (ou o Terminal).
4. Kit novo no repo? **Atualizar kit** e coletar de novo.

## Reconstruir o APK

No repo (JDK 17+):

```sh
sh apk/build.sh   # gera assets/kit da raiz, gradlew assembleRelease, apk/dist/caixa-preta.apk
```

Assina com `apk/keystore.jks` (alias `caixa`, senha em `apk/keystore.properties`).