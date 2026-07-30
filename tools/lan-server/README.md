# Serveur de jeu Hedgewars pour le réseau local

Serveur de jeu officiel Hedgewars (celui de `gameServer/`, en Haskell), compilé
en mode **non officiel** : pas de base de données, pas de compte hedgewars.org,
pas de mot de passe. Les joueurs entrent en invité avec un simple pseudo.

Sert à mettre au point le multijoueur en ligne du portage Android sans toucher
au serveur public. Prévu pour tourner **sur le réseau local uniquement**.

## Démarrage rapide

```bash
tools/lan-server/build.sh && tools/lan-server/run.sh
```

Le serveur écoute alors sur le port **46631** de toutes les interfaces.
`run.sh` affiche l'adresse locale à laquelle les autres appareils doivent se
connecter, et `status.sh` la rappelle. Les autres commandes :

| Commande | Effet |
|---|---|
| `run.sh` | démarre en tâche de fond |
| `run.sh -f` | démarre au premier plan (Ctrl-C pour arrêter) |
| `run.sh -p 46632` | autre port |
| `status.sh` | processus, port en écoute, connexions, fin du journal |
| `stop.sh` | arrête le serveur |
| `hw-admin.py` | console d'administration |
| `selftest.py` | vérifie que tout fonctionne (18 contrôles) |

Le binaire, les journaux et le fichier PID vivent dans `~/hedgewars-server/`
(hors dépôt). Chaque démarrage crée un journal horodaté dans `logs/`, et
`logs/current.log` pointe vers le dernier.

Prérequis, déjà installés sur ce PC : `ghc`, `cabal-install` (compilation),
`tshark`, `nmap` (audit). La première compilation prend quelques minutes, les
suivantes quelques secondes.

## Administrer

```bash
tools/lan-server/hw-admin.py
```

Ouvre une console interactive : vue des joueurs et des salles, évènements en
direct (arrivées, départs, chat, création de salles), et les commandes
d'administration. `help` les liste. En une fois, sans entrer dans la console :

```bash
tools/lan-server/hw-admin.py kick untel
```

| Commande | Effet |
|---|---|
| `status` | joueurs connectés et salles, avec leur état |
| `refresh` | reprend une vue neuve (voir la limite plus bas) |
| `kick <pseudo>` | éjecte un joueur |
| `ban <pseudo> <secondes> [motif]` | bannit l'adresse IP du joueur connecté |
| `banip <ip> <secondes> [motif]` | bannit une adresse (expression régulière) |
| `bannick <pseudo> <secondes> [motif]` | bannit un pseudo (expression régulière) |
| `banlist` / `unban <entrée>` | liste et lève les bannissements |
| `say <message>` | annonce à tout le serveur |
| `motd <message>` | change le message d'accueil |
| `stats` | clients et salles par version de jeu |
| `raw <commande> [args]` | envoie une commande de protocole brute |
| `trace` | affiche le protocole brut dans les deux sens |

**Les droits d'administrateur ne sont accordés qu'aux connexions venant de la
machine qui héberge le serveur.** C'est le mécanisme d'origine du serveur, et
c'est ce qui protégera le futur VPS : personne ne peut devenir administrateur
depuis Internet. Pour administrer un serveur distant, passer par un tunnel :

```bash
ssh -L 46631:localhost:46631 utilisateur@le-vps
```

puis lancer `hw-admin.py` en local, qui parlera au serveur distant.

## Ce qu'il faut savoir sur les bannissements

- Ils sont **en mémoire** : un redémarrage du serveur les efface. Suffisant en
  local ; à reprendre pour le VPS.
- Le motif est une **expression régulière**, insensible à la casse :
  `banip 192\.168\.1\..*` bannit tout le sous-réseau.
- Un `kick` pose automatiquement un ban de 60 secondes sur l'IP visée. Si le
  joueur est sur la même machine que le serveur, cela bloque aussi les autres
  clients locaux pendant une minute — `unban 127.0.0.1` lève la sanction.
- **Un administrateur n'est jamais bloqué par un bannissement de pseudo** : la
  branche « admin » du serveur ne fait pas ce contrôle. Comme l'admin, c'est
  quiconque se connecte depuis la machine hôte, un ban de pseudo ne se teste pas
  en local — il faut un vrai client du réseau.

## Auditer

En remplaçant `<ip>` par l'adresse affichée au démarrage :

```bash
nmap -Pn -p 1-1024,46631 <ip>                # ce que la machine expose
sudo tshark -i any -f "tcp port 46631" -T fields -e data.text   # trafic en clair
tools/lan-server/hw-admin.py --raw status    # même chose, sans sudo
```

Le protocole est **entièrement en clair** : pseudos, messages de chat et
commandes de partie circulent en texte lisible, sans chiffrement ni
authentification. C'est le protocole officiel de Hedgewars, pas une simplification.
`hw-admin.py --raw` (ou `trace` dans la console) affiche exactement ce qui passe
sur le fil, sans privilège particulier.

Vérifier l'état du pare-feu avec `sudo ufw status` ; s'il est actif, ouvrir le
port pour le réseau local seulement (adapter le sous-réseau) :

```bash
sudo ufw allow from 192.168.0.0/16 to any port 46631 proto tcp comment 'Hedgewars LAN'
```

Deux points de vigilance :

- Le serveur écoute sur **toutes** les interfaces. Si un VPN maillé est actif sur
  la machine (Tailscale, ZeroTier…), il devient joignable depuis ce réseau aussi
  — pratique pour tester à distance, à condition de le savoir.
- **Ne redirige pas le port 46631 sur ta box.** Rien ici n'est prévu pour être
  exposé à Internet ; c'est l'objet de l'étape VPS.

## Limites connues

- **Le compteur de joueurs d'une salle se fige.** Le serveur ne rediffuse la
  fiche d'une salle au lobby que sur ajout d'équipe, début et fin de manche —
  pas sur une simple entrée ou sortie. Et il ne répond qu'une seule fois à la
  demande de liste par connexion. La commande `refresh` rouvre donc une
  connexion pour obtenir une photo à jour ; en mode une-fois, `hw-admin.py
  status` est toujours à jour puisqu'il se connecte à chaque appel.
- **Les versions de jeu ne se mélangent pas.** Chaque salle porte la version de
  protocole de son créateur, et on ne peut rejoindre qu'une salle de sa propre
  version. Notre portage Android est en **protocole 60** (1.1.0-dev) alors que
  le client PC installé ici (snap Hedgewars 1.0.0) est en **59** : les deux
  cohabitent sur le serveur et se voient dans la liste, mais ne peuvent pas
  jouer ensemble. À garder en tête pour l'étape « serveur officiel », où la
  population est en 1.0.0.
- Le serveur déconnecte un client silencieux depuis ~30 s (contrôle de présence
  toutes les 30 s), et coupe court aux excès de messages (anti-flood sur le
  chat, les messages de partie et les entrées en salle).

## Deux correctifs apportés au serveur

Le serveur du dépôt a été corrigé sur deux points, sans quoi rien de tout cela
ne fonctionne. Ils sont dans `gameServer/`, à part et faciles à relire.

**1. L'adresse du client est prise en numérique** (`Utils.hs`, `sockAddr2String`).
Le serveur faisait une résolution DNS inverse, si bien que `127.0.0.1` devenait
`localhost` — qui ne figure pas dans la liste des adresses locales : *personne*
n'obtenait les droits d'administrateur en mode non officiel. Le correctif ajoute
`NI_NUMERICHOST`. Il rend aussi les bannissements par IP fiables (ils portaient
sur un nom d'hôte quand il en existait un) et ferme une élévation de privilège :
sans lui, sur un serveur public, un joueur maître de son enregistrement DNS
inverse pouvait se déclarer `localhost` et devenir administrateur.

**2. Une option `--allow-fast-reconnects`** (`Opts.hs`, `CoreTypes.hs`,
`Actions.hs`). Le serveur refuse par défaut plus de deux connexions par machine
et par tranche de deux minutes, ce qui rend impossible le va-et-vient d'un client
en cours de développement. L'option lève cette limite ; **elle est désactivée par
défaut**, donc sans elle le serveur se comporte exactement comme l'officiel.
`run.sh` la passe puisqu'il s'agit d'un serveur de développement — mettre
`HW_SERVER_STRICT=1` pour retrouver le comportement d'origine :

```bash
HW_SERVER_STRICT=1 tools/lan-server/run.sh
```

Sur le VPS, laisser la limite active (donc `HW_SERVER_STRICT=1`).

## Vérifier que tout marche

```bash
tools/lan-server/selftest.py
```

18 contrôles sur un serveur en marche : connexion, droits d'admin en local et
leur absence depuis le réseau, lobby, création et occupation d'une salle,
bannissement par pseudo puis levée, kick et son ban temporaire, annonce globale,
cohabitation des protocoles 59 et 60. Les faux clients qu'il crée sont refermés à
la fin ; il ne laisse aucun bannissement derrière lui.

Depuis un autre appareil du réseau, pour vérifier que le serveur est bien
joignable (`<ip>` étant l'adresse affichée au démarrage) :

```bash
nc <ip> 46631
```

La réponse doit commencer par `CONNECTED`. Elle se termine par un `BYE Ping
timeout` au bout d'une trentaine de secondes : c'est normal, `nc` ne sait pas
répondre aux `PING` du serveur.
