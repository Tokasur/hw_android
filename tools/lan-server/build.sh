#!/usr/bin/env bash
# Compile le serveur de jeu Hedgewars (Rust, rust/hedgewars-server) en mode NON
# officiel et l'installe dans le répertoire d'exécution.
#
# Mode non officiel = sans la feature cargo « official-server » : pas de base
# MySQL, pas de comptes hedgewars.org, pas de mot de passe. Les joueurs entrent
# en invité avec un simple pseudo. C'est le mode par défaut du projet amont.
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
SRC_DIR="$REPO_ROOT/rust/hedgewars-server"
RUN_DIR="${HW_SERVER_DIR:-$HOME/hedgewars-server}"
BUILD_DIR="$RUN_DIR/build-rust"

command -v cargo >/dev/null 2>&1 || PATH="$HOME/.cargo/bin:$PATH"
if ! command -v cargo >/dev/null 2>&1; then
    echo "ERREUR : cargo est introuvable (https://rustup.rs)." >&2
    exit 1
fi

echo "== Compilation du serveur =="
echo "   sources : $SRC_DIR"
echo "   $(rustc --version)"

cargo build --release --manifest-path "$SRC_DIR/Cargo.toml" --target-dir "$BUILD_DIR"

install -D -m 0755 "$BUILD_DIR/release/hedgewars-server" "$RUN_DIR/hedgewars-server"
mkdir -p "$RUN_DIR/logs"

echo
echo "== Terminé =="
echo "   binaire : $RUN_DIR/hedgewars-server ($(du -h "$RUN_DIR/hedgewars-server" | cut -f1))"
echo "   mode    : NON officiel (invités sans compte, admin depuis la machine hôte)"
echo
echo "   Démarrer : $REPO_ROOT/tools/lan-server/run.sh"
