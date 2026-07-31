#!/usr/bin/env bash
# Hedgewars — lancement pour les tests en réseau, sous Wine (Linux).
#
# Même principe que play.bat : un pseudo demandé à chaque lancement, un profil
# par pseudo, donc autant d'instances qu'on veut sur la même machine. Utile
# pour charger le serveur depuis le PC de développement.
#
# À poser à côté de hedgewars.exe.
set -euo pipefail

cd "$(dirname "$0")"

if [ ! -f hedgewars.exe ]; then
    echo "hedgewars.exe est introuvable : place ce script dans le dossier du jeu." >&2
    exit 1
fi

command -v wine >/dev/null || { echo "wine n'est pas installé." >&2; exit 1; }

mkdir -p profiles
server_file=profiles/serveur.txt
server=$(cat "$server_file" 2>/dev/null || true)

echo
echo "  === Hedgewars — partie en réseau ==="
echo
read -rp "  Pseudo (différent pour chaque fenêtre) : " nick
[ -n "$nick" ] || { echo "  Il faut un pseudo." >&2; exit 1; }

if [ -n "$server" ]; then
    read -rp "  Serveur [$server] : " new_server
    server=${new_server:-$server}
else
    read -rp "  Serveur (adresse du PC qui héberge) : " server
fi
[ -n "$server" ] || { echo "  Il faut une adresse de serveur." >&2; exit 1; }
printf '%s\n' "$server" > "$server_file"

host=${server%%:*}
port=${server##*:}
[ "$port" = "$server" ] && port=46631

profile="profiles/$nick"
mkdir -p "$profile"
# Le pseudo et le serveur, et pas d'écran de bienvenue : la fenêtre est prête
# à jouer. Sans --config-dir toutes les instances partageraient ces réglages.
cat > "$profile/settings.ini" <<EOF
[net]
nick=$nick
ip=$host
port=$port
[frontend]
firstLaunch=false
EOF

echo
echo "  $nick se connecte à $host:$port"
echo "  Dans le jeu : Réseau > Jouer en réseau local > Indiquer une adresse."
echo

exec wine hedgewars.exe "--config-dir=$(pwd)/$profile"
