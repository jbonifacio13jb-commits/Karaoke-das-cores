# Catálogo online — Videokê Show / Karaokê das Cores

Repositório: https://github.com/jbonifacio13jb-commits/Karaoke-das-cores
Branch: `main`.

## Atualizar músicas e códigos

Os arquivos de referência são `catalogo/lista.txt` e `catalogo/cantores-atualizado.txt`.
Substitua os dois arquivos no GitHub quando atualizar a coleção. O app os consulta
a cada abertura e no botão ATUALIZAR do catálogo. As versões JSON servem como
compatibilidade quando os TXT não estiverem disponíveis. Não deixe duas listas
divergentes: se editar apenas JSON e os TXT existirem, os TXT prevalecem.

Os MP4 não são enviados nem baixados do GitHub: ficam no aparelho ou pendrive.
O app associa o código existente no início do nome do MP4 à lista online.
Quando o código está no catálogo mas o MP4 não está conectado, a música é
identificada, porém não entra na fila.

## Capas

Crie a pasta `catalogo/capas/` (ou `CAPAS/` na raiz) e envie as imagens reais.
Exemplo de nomes: `Luan Santana.jpg`, `Sandy e Júnior.png`, `Alcione.webp`.
A identificação desconsidera maiúsculas, acentos e espaços múltiplos.
O índice `catalogo/capas.json` é atualizado pelo workflow
`.github/workflows/catalogo-capas.yml`. Se necessário execute manualmente
"Atualizar índice de capas" na aba Actions. O app também tenta consultar a árvore
pública quando não há índice útil. Nenhum token é armazenado no HTML.

O catálogo já inclui os dados enviados; as capas ainda não estão no repositório.
Não foram incluídas imagens fictícias. As capas anteriores no aparelho continuam
funcionando e servem como alternativa quando a imagem online falha.

## Offline

O aplicativo incorpora uma lista inicial e tenta reutilizar o último catálogo
online salvo no armazenamento do navegador/WebView. Imagens remotas só podem
aparecer sem rede se estiverem no cache do dispositivo; capas e vídeos locais
continuam disponíveis.
