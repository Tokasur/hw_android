#!/usr/bin/env bash
# Arrête le serveur de jeu Hedgewars démarré par run.sh.
set -euo pipefail

RUN_DIR="${HW_SERVER_DIR:-$HOME/hedgewars-server}"
PID_FILE="$RUN_DIR/server.pid"

if [ ! -f "$PID_FILE" ]; then
    echo "Aucun serveur enregistré (pas de $PID_FILE)."
    # Filet : un serveur lancé à la main resterait invisible du PID file.
    if pgrep -x hedgewars-server >/dev/null 2>&1; then
        echo "Attention : un processus hedgewars-server tourne pourtant :"
        pgrep -ax hedgewars-server
        echo "  Pour l'arrêter : pkill -x hedgewars-server"
    fi
    exit 0
fi

PID="$(cat "$PID_FILE")"

if ! kill -0 "$PID" 2>/dev/null; then
    echo "Le serveur (PID $PID) ne tourne plus. Nettoyage du fichier PID."
    rm -f "$PID_FILE"
    exit 0
fi

kill "$PID"
for _ in $(seq 30); do
    sleep 0.1
    kill -0 "$PID" 2>/dev/null || break
done

if kill -0 "$PID" 2>/dev/null; then
    echo "Arrêt propre refusé, envoi de SIGKILL."
    kill -9 "$PID" 2>/dev/null || true
    sleep 0.3
fi

rm -f "$PID_FILE"
echo "Serveur arrêté (PID $PID)."
