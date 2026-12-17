
from pathlib import Path
import hashlib
import json

# Detecta automaticamente a raiz do repositório.
script_dir = Path(__file__).resolve().parent

if script_dir.name.lower() == "scripts":
    root = script_dir.parent
else:
    root = script_dir

catalogo = root / "catalogo"
pasta_capas = catalogo / "capas"
arquivo_indice = catalogo / "capas.json"

# Confere a estrutura necessária.
if not catalogo.is_dir():
    raise SystemExit("ERRO: pasta catalogo não encontrada.")

if not pasta_capas.is_dir():
    raise SystemExit("ERRO: pasta catalogo/capas não encontrada.")

extensoes = {".jpg", ".jpeg", ".png", ".webp", ".gif"}
pastas_validas = {
    "capa", "capas", "cover", "covers",
    "artistas", "cantores"
}

capas = []

for arquivo in sorted(root.rglob("*")):
    if not arquivo.is_file():
        continue

    if arquivo.suffix.lower() not in extensoes:
        continue

    relativo = arquivo.relative_to(root)

    if any(parte.startswith(".") for parte in relativo.parts):
        continue

    pastas = {parte.lower() for parte in relativo.parts[:-1]}

    especial = (
        arquivo.stem.lower() in {
            "logo", "qrlista", "catalogo de musicas",
            "capaoficial", "bgpadrao"
        }
        or arquivo.stem.lower().startswith(
            ("bgoficial", "bgprincipal")
        )
    )

    if not pastas.intersection(pastas_validas) and not especial:
        continue

    capas.append({
        "path": relativo.as_posix(),
        "version": hashlib.sha256(
            arquivo.read_bytes()
        ).hexdigest()[:16]
    })

# Gera o índice no caminho correto.
arquivo_indice.write_text(
    json.dumps(
        {
            "schemaVersion": 1,
            "covers": capas
        },
        ensure_ascii=False,
        indent=2
    ) + "\n",
    encoding="utf-8"
)

print(f"SUCESSO: {len(capas)} imagens indexadas.")
print(f"Índice criado em: {arquivo_indice}")
