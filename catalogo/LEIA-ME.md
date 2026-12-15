# Catálogo online do Videokê Show

Este diretório contém os arquivos públicos consultados pelo `index.html` ao iniciar.

- `musicas.json`: código, título, artista e caminho relativo do vídeo.
- `cantores.json`: artista e códigos associados.
- `versao.json`: versão do formato do catálogo.

## Como publicar a primeira lista real

1. Abra o Videokê e selecione a pasta `KARAOKÊ` para ele examinar os vídeos.
2. A aplicação gera `catalogo_pendente.json` e `cantores_pendente.json` (se a ponte Android oferecer gravação) ou permite exportar o catálogo pendente pelo navegador.
3. Revise os códigos e os nomes dos artistas.
4. Substitua `catalogo/musicas.json` pelo conteúdo de `catalogo_pendente.json` e `catalogo/cantores.json` pelo conteúdo de `cantores_pendente.json` no GitHub.
5. Na próxima inicialização, a TV consulta os arquivos públicos atualizados.

## Limite de segurança

O app lê estes arquivos sem login. Ele não grava diretamente no GitHub porque isso exigiria uma credencial privada no dispositivo, o que não é seguro. Para envio automático de mão dupla, configure um serviço HTTPS autenticado em `VSK_SYNC_CONFIG.apiUrl`; nunca coloque token do GitHub no HTML.
