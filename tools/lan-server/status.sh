#!/usr/bin/env bash
# État du serveur de jeu Hedgewars : processus, port, connexions en cours.
set -uo pipefail

RUN_DIR="${HW_SERVER_DIR:-$HOME/hedgewars-server}"
PORT="${HW_SERVER_PORT:-46631}"
PID_FILE="$RUN_DIR/server.pid"
LOG_DIR="$RUN_DIR/logs"

echo "== Serveur Hedgewars =="

RUNNING=0
if [ -f "$PID_FILE" ] && kill -0 "$(cat "$PID_FILE")" 2>/dev/null; then
    PID="$(cat "$PID_FILE")"
    RUNNING=1
    echo "  état    : EN MARCHE (PID $PID)"
    echo "  démarré : $(ps -o lstart= -p "$PID" 2>/dev/null | sed 's/^ *//')"
    echo "  mémoire : $(ps -o rss= -p "$PID" 2>/dev/null | awk '{printf "%.1f Mo", $1/1024}')"
else
    echo "  état    : ARRÊTÉ"
fi

echo
echo "== Écoute réseau =="
LISTEN="$(ss -tlnp 2>/dev/null | grep ":$PORT ")"
if [ -n "$LISTEN" ]; then
    echo "$LISTEN" | sed 's/^/  /'
else
    echo "  rien en écoute sur le port $PORT"
fi

LAN_IP="$(ip -4 -o addr show scope global 2>/dev/null | awk '{split($4,a,"/"); print a[1]; exit}')"
[ -n "$LAN_IP" ] && echo "  adresse locale : $LAN_IP:$PORT"

echo
echo "== Clients connectés =="
CONNS="$(ss -tn state established "sport = :$PORT" 2>/dev/null | tail -n +2)"
if [ -n "$CONNS" ]; then
    echo "$CONNS" | awk '{print "  " $4 "  <-  " $5}'
    echo "  ($(echo "$CONNS" | wc -l) connexion(s))"
else
    echo "  aucune"
fi

if [ "$RUNNING" = 1 ]; then
    echo
    echo "  Détail des joueurs et des salles : $(cd "$(dirname "$0")" && pwd)/hw-admin.py status"
fi

if [ -f "$LOG_DIR/current.log" ]; then
    echo
    echo "== 10 dernières lignes du journal =="
    tail -10 "$LOG_DIR/current.log" | sed 's/^/  /'
fi
