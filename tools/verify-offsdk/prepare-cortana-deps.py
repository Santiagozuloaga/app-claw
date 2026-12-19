#!/usr/bin/env python3
"""
Reconstruye el árbol de módulos con nombres planos que el runtime de Cortana importa.

El checkout de Cortana guarda sus ficheros con el nombre ISO-SAGE
(`2024-06-19_CLAW_CONFIG_V01.py`), pero su código importa por nombre plano
(`from config import ...`, `from memory.store import ...`). Este script copia los
mismos fuentes a un directorio de dependencias con los nombres que el importador
resuelve, sin tocar el checkout original.

Uso:
    python prepare-cortana-deps.py [<checkout-cortana>] [<dir-deps>]
"""

import re
import shutil
import sys
from pathlib import Path

ISO_SAGE = re.compile(r"^\d{4}-\d{2}-\d{2}_CLAW_(.+)_V\d+(\.py)?$")

# El paquete de memoria se llama `memory` en runtime, no `memory_package`.
PAQUETES = {"memory_package": "memory"}


def nombre_plano(nombre: str) -> str | None:
    """`2024-06-19_CLAW_CONFIG_V01.py` -> `config.py`; None si no sigue la convención."""
    coincidencia = ISO_SAGE.match(nombre)
    if not coincidencia:
        return None
    plano = coincidencia.group(1).lower()
    if nombre.endswith(".py") and not plano.endswith(".py"):
        plano += ".py"
    return plano


def nombres_importados(checkout: Path) -> set[str]:
    """Módulos que el código importa en la raíz (los de la stdlib se filtran luego)."""
    patron = re.compile(r"^\s*(?:from|import)\s+([a-z_][a-z0-9_]*)", re.MULTILINE)
    nombres: set[str] = set()
    for origen in (checkout / "01_SRC", checkout / "00_SOPORTE"):
        if not origen.is_dir():
            continue
        for fichero in origen.rglob("*.py"):
            try:
                texto = fichero.read_text(encoding="utf-8", errors="replace")
            except OSError:
                continue
            nombres.update(patron.findall(texto))
    return nombres


def resolver_aliases(deps: Path, nombres: set[str]) -> list[str]:
    """
    El renombrado ISO-SAGE añade descriptores (`agent_core.py` era `agent.py`), así que el
    código importa nombres que no existen tal cual. Se crea un alias sólo cuando el nombre
    pedido no existe y hay un único candidato razonable en el árbol.
    """
    alias: list[str] = []
    for nombre in sorted(nombres):
        if nombre in sys.stdlib_module_names:
            continue
        if (deps / f"{nombre}.py").exists() or (deps / nombre).is_dir():
            continue
        candidatos = [
            f for f in deps.glob("*.py")
            if f.stem == nombre
            or f.stem.startswith(nombre + "_")
            or nombre.endswith(f.stem)
        ]
        if len(candidatos) != 1:
            continue
        origen = candidatos[0]
        shutil.copy(origen, deps / f"{nombre}.py")
        alias.append(f"{nombre}.py <- {origen.name}")
    return alias


def construir(checkout: Path, deps: Path) -> int:
    if deps.exists():
        shutil.rmtree(deps)
    deps.mkdir(parents=True)

    for origen in (checkout / "01_SRC", checkout / "00_SOPORTE"):
        if not origen.is_dir():
            continue
        for fichero in origen.glob("*.py"):
            plano = nombre_plano(fichero.name)
            if plano:
                shutil.copy(fichero, deps / plano)

    origen_src = checkout / "01_SRC"
    if origen_src.is_dir():
        for paquete in origen_src.iterdir():
            if not paquete.is_dir():
                continue
            plano = nombre_plano(paquete.name)
            if not plano:
                continue
            destino = deps / PAQUETES.get(plano, plano)
            destino.mkdir(parents=True, exist_ok=True)
            for fichero in paquete.iterdir():
                if not fichero.is_file():
                    continue
                if fichero.name == "__init__.py":
                    shutil.copy(fichero, destino / "__init__.py")
                    continue
                interior = nombre_plano(fichero.name)
                if interior and interior.startswith(destino.name + "_"):
                    interior = interior[len(destino.name) + 1:]
                if interior:
                    shutil.copy(fichero, destino / interior)

    for linea in resolver_aliases(deps, nombres_importados(checkout)):
        print(f"ALIAS {linea}")

    return len(list(deps.iterdir()))


def main() -> int:
    checkout = Path(sys.argv[1]) if len(sys.argv) > 1 else Path.cwd()
    deps = Path(sys.argv[2]) if len(sys.argv) > 2 else checkout / "out-mission-deps"
    if not (checkout / "01_SRC").is_dir():
        print(f"El checkout no tiene 01_SRC: {checkout}", file=sys.stderr)
        return 1
    total = construir(checkout, deps)
    print(f"DEPS_CORTANA_LISTAS {total} entradas en {deps}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
