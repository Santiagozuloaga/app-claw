#!/usr/bin/env bash
# Ejecuta la misión v0 real (SAGE -> Cortana -> evidencia -> rollback) sin dispositivo.
#
# Requiere SAGE levantado en MISSION_SAGE_URL y Ollama con el modelo indicado.
# El checkout de Cortana y sus dependencias se pueden pasar por entorno; por defecto
# se usan el checkout del repo y un directorio de dependencias generado aquí.
set -euo pipefail

V="$(cd "$(dirname "$0")" && pwd)"
REPO="$(cd "$V/../.." && pwd)"

MISSION_CORTANA_DIR="${MISSION_CORTANA_DIR:-$REPO}"
MISSION_CORTANA_DEPS="${MISSION_CORTANA_DEPS:-$V/out-mission-deps}"
MISSION_SAGE_URL="${MISSION_SAGE_URL:-http://127.0.0.1:8000}"
MISSION_WORK_DIR="${MISSION_WORK_DIR:-$V/out-mission-work}"
export MISSION_CORTANA_DIR MISSION_CORTANA_DEPS MISSION_SAGE_URL MISSION_WORK_DIR

python "$V/prepare-cortana-deps.py" "$MISSION_CORTANA_DIR" "$MISSION_CORTANA_DEPS"
mkdir -p "$MISSION_WORK_DIR"

bash "$V/run.sh" verify.VerifyMissionV0Kt
