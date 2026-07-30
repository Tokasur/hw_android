#!/usr/bin/env bash
# Compile le serveur de jeu Hedgewars (Haskell) en mode NON officiel et
# l'installe dans le répertoire d'exécution.
#
# Mode non officiel = sans le flag cabal « officialServer » : pas de base MySQL,
# pas de comptes hedgewars.org, pas de mot de passe. Les joueurs entrent en
# invité avec un simple pseudo. C'est le mode par défaut du projet amont.
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
SRC_DIR="$REPO_ROOT/gameServer"
RUN_DIR="${HW_SERVER_DIR:-$HOME/hedgewars-server}"
BUILD_DIR="$RUN_DIR/build"

for tool in cabal ghc; do
    if ! command -v "$tool" >/dev/null 2>&1; then
        echo "ERREUR : $tool est introuvable." >&2
        echo "  sudo apt install ghc cabal-install" >&2
        exit 1
    fi
done

echo "== Compilation du serveur =="
echo "   sources : $SRC_DIR"
echo "   ghc     : $(ghc --numeric-version), cabal $(cabal --numeric-version)"

mkdir -p "$BUILD_DIR"

# L'index des paquets doit exister au moins une fois.
if [ ! -d "$HOME/.cabal/packages" ] && [ ! -d "${XDG_CACHE_HOME:-$HOME/.cache}/cabal/packages" ]; then
    echo "== Première utilisation : récupération de l'index des paquets =="
    cabal update
fi

cd "$SRC_DIR"
cabal v2-build exe:hedgewars-server \
    --flags=-officialServer \
    --builddir="$BUILD_DIR"

BIN="$(cabal list-bin exe:hedgewars-server --flags=-officialServer --builddir="$BUILD_DIR")"

install -D -m 0755 "$BIN" "$RUN_DIR/hedgewars-server"
mkdir -p "$RUN_DIR/logs"

echo
echo "== Terminé =="
echo "   binaire : $RUN_DIR/hedgewars-server ($(du -h "$RUN_DIR/hedgewars-server" | cut -f1))"
echo "   mode    : NON officiel (invités sans compte, admin depuis la machine hôte)"
echo
echo "   Démarrer : $REPO_ROOT/tools/lan-server/run.sh"
