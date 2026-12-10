# Prompt para o agente

Cole isto num `claude` aberto no diretorio do pendrive (ou na caixa, com o
pendrive encaixado):

> Leia o LEIA-ME.md deste diretorio. Rode `sh coleta.sh --instalar` (uma vez;
> se pedir sudo, peca) e depois `sh coleta.sh`. Se o operador pedir acesso
> remoto para a casa, rode tambem `sh coleta.sh --shell`. Confira o
> `MANIFESTO.txt`, o `CAIXA-PRONTO.txt` e, se rodou `--shell`, o
> `CAIXA-SHELL.txt` na raiz do pendrive — o `coleta.sh` ja tenta subir o
> resultado sozinho (habeas.courses, depois GitHub, depois scp; so fica no
> pendrive se os tres falharem), nao precisa de GitHub nem `gh` para isso.
> No fim me diga, em topicos curtos: qual destino subiu e o link (ou
> "ficou so no pendrive"), numero de arquivos do manifesto, o conteudo do
> `CAIXA-SHELL.txt` se existir, e todas as linhas `falta:` do `00-log.txt`.
