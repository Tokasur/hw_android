#!/usr/bin/env bash
# Démarre le serveur de jeu Hedgewars sur le réseau local.
#
#   run.sh              démarre en tâche de fond (log dans ~/hedgewars-server/logs)
#   run.sh -f           démarre au premier plan (Ctrl-C pour arrêter)
#   run.sh -p 46632     autre port
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
RUN_DIR="${HW_SERVER_DIR:-$HOME/hedgewars-server}"
PORT="${HW_SERVER_PORT:-46631}"
FOREGROUND=0

while getopts "fp:h" opt; do
    case "$opt" in
        f) FOREGROUND=1 ;;
        p) PORT="$OPTARG" ;;
        h) sed -n '2,7p' "$0" | sed 's/^# \?//'; exit 0 ;;
        *) exit 2 ;;
    esac
done

BIN="$RUN_DIR/hedgewars-server"
PID_FILE="$RUN_DIR/server.pid"
LOG_DIR="$RUN_DIR/logs"

if [ ! -x "$BIN" ]; then
    echo "ERREUR : serveur non compilé ($BIN)." >&2
    echo "  Lance d'abord : $(dirname "$0")/build.sh" >&2
    exit 1
fi

if [ -f "$PID_FILE" ] && kill -0 "$(cat "$PID_FILE")" 2>/dev/null; then
    echo "Le serveur tourne déjà (PID $(cat "$PID_FILE")). Voir status.sh." >&2
    exit 1
fi

mkdir -p "$LOG_DIR"

# Le serveur relance « ./hedgewars-server » sur la commande protocole
# RESTART_SERVER : il faut donc que son répertoire courant soit celui du binaire.
cd "$RUN_DIR"

LAN_IP="$(ip -4 -o addr show scope global 2>/dev/null | awk '{split($4,a,"/"); print a[1]; exit}')"

# Le serveur refuse par défaut plus de 2 connexions par machine et par tranche
# de 2 minutes, ce qui rend impossible le va-et-vient d'un client en cours de
# développement. On lève la limite sur ce serveur de développement ; mettre
# HW_SERVER_STRICT=1 pour retrouver le comportement du serveur officiel.
ARGS=(--port "$PORT" --dedicated True)
if [ "${HW_SERVER_STRICT:-0}" != "1" ]; then
    ARGS+=(--allow-fast-reconnects)
fi

if [ "$FOREGROUND" = 1 ]; then
    echo "Serveur Hedgewars — port $PORT — Ctrl-C pour arrêter"
    echo "  joignable sur ${LAN_IP:-<ip locale>}:$PORT"
    exec "$BIN" "${ARGS[@]}"
fi

LOG_FILE="$LOG_DIR/server-$(date +%Y%m%d-%H%M%S).log"
nohup "$BIN" "${ARGS[@]}" >"$LOG_FILE" 2>&1 &
SERVER_PID=$!
echo "$SERVER_PID" >"$PID_FILE"

# Laisser au serveur le temps d'ouvrir sa socket avant de confirmer.
for _ in $(seq 20); do
    sleep 0.1
    if ! kill -0 "$SERVER_PID" 2>/dev/null; then
        echo "ERREUR : le serveur s'est arrêté au démarrage. Log :" >&2
        tail -20 "$LOG_FILE" >&2
        rm -f "$PID_FILE"
        exit 1
    fi
    if ss -tln 2>/dev/null | grep -q ":$PORT "; then
        break
    fi
done

ln -sf "$(basename "$LOG_FILE")" "$LOG_DIR/current.log"

echo "Serveur démarré (PID $SERVER_PID)"
echo "  port    : $PORT"
echo "  adresse : ${LAN_IP:-<ip locale>}:$PORT  (réseau local uniquement)"
echo "  log     : $LOG_FILE"
if [ "${HW_SERVER_STRICT:-0}" != "1" ]; then
    echo "  mode    : développement (limite anti-reconnexion levée)"
fi
echo
echo "  Administrer : $SCRIPT_DIR/hw-admin.py"
echo "  Arrêter     : $SCRIPT_DIR/stop.sh"
