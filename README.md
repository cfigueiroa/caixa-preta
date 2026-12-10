# caixa-preta

Kit de coleta em pendrive para Ubuntu e Android TV. So `sh`, manifesto sha256,
sobe sozinho (habeas.courses, GitHub ou scp, nessa ordem) e abre `--shell`
(root + túnel) pra casa entrar sem o operador precisar ter GitHub. Detalhes e
comandos: [LEIA-ME.md](LEIA-ME.md). Prompt pronto para agentes: [PROMPT.md](PROMPT.md).

| arquivo | o que e |
|---|---|
| `preparar.sh` | roda no computador de preparo: monta o pendrive (`CAIXA`) |
| `coleta.sh` | a coleta em si; `--instalar` liga o modo automatico, `--shell` abre root + shell |
| `auto.sh` | dispara a coleta quando o pendrive e plugado (udev) |
| `caixa-udev.rules` | regra udev do rotulo `CAIXA` |
| `ssl-hook.js` | hook de frida para o TLS em claro do portal (`--frida`) |
| `PROMPT.md` | prompt para colar num agente |
