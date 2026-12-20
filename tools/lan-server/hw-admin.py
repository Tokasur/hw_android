#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Console d'administration pour un serveur de jeu Hedgewars.

Parle le protocole réseau officiel (texte, port 46631). Connecté depuis la
machine qui héberge le serveur, on reçoit automatiquement les droits
d'administrateur : le serveur accorde le flag « a » à toute connexion venant de
127.0.0.1 (gameServer/OfficialServer/DBInteraction.hs).

Usage :
    hw-admin.py                       console interactive (vue live + commandes)
    hw-admin.py <commande> [args...]  exécution unique puis sortie
    hw-admin.py watch                 flux d'évènements en continu

Options : --host H  --port P  --nick N  --raw (trace le protocole brut)
"""

import argparse
import queue
import shlex
import socket
import sys
import threading
import time

DEFAULT_HOST = "127.0.0.1"
DEFAULT_PORT = 46631
DEFAULT_NICK = "admin"

# Version de protocole annoncée au serveur. 60 = Hedgewars 1.1.0-dev, celle de
# notre arbre (CMakeLists.txt: HEDGEWARS_PROTO_VER). Avec 60 le serveur envoie
# les salles au format long (10 champs, n° de protocole inclus).
PROTO_VERSION = 60

# Drapeaux de client du protocole, tels qu'envoyés dans CLIENT_FLAGS.
FLAG_LABELS = {
    "a": "admin",
    "u": "enregistré",
    "c": "contributeur",
    "i": "en salle",
    "h": "maître de salle",
    "r": "prêt",
    "g": "en jeu",
}

RESET = "\033[0m"
BOLD = "\033[1m"
DIM = "\033[2m"
RED = "\033[31m"
GREEN = "\033[32m"
YELLOW = "\033[33m"
BLUE = "\033[34m"
CYAN = "\033[36m"


class ProtocolError(Exception):
    pass


class Disconnected(Exception):
    pass


def split_packets(buf):
    """Découpe un flux en paquets. Rend (paquets, reste non consommé).

    Un paquet est une liste de champs séparés par \\n, terminée par une ligne
    vide. Le serveur laisse traîner un \\n de trop quand le dernier champ d'un
    message est vide (BANLIST sans ban, par exemple), d'où les champs vides de
    tête qu'on écarte — c'est le comportement de takePacks côté serveur.
    """
    packets = []
    while True:
        idx = buf.find("\n\n")
        if idx < 0:
            return packets, buf
        fields = buf[:idx].split("\n")
        buf = buf[idx + 2:]
        while fields and fields[0] == "":
            fields.pop(0)
        if fields:
            packets.append(fields)


class Room:
    """Une salle telle que décrite par ROOMS / ROOM ADD / ROOM UPD."""

    __slots__ = ("flags", "name", "players", "teams", "master", "map",
                 "script", "scheme", "ammo", "proto")

    def __init__(self, fields):
        self.flags = fields[0]
        self.name = fields[1]
        self.players = fields[2]
        self.teams = fields[3]
        self.master = fields[4]
        self.map = fields[5]
        self.script = fields[6]
        self.scheme = fields[7]
        self.ammo = fields[8]
        self.proto = fields[9] if len(fields) > 9 else "?"

    # Le serveur préfixe les drapeaux d'un '-' puis ajoute une lettre par état.
    @property
    def in_game(self):
        return "g" in self.flags

    @property
    def locked(self):
        return "p" in self.flags

    @property
    def joins_restricted(self):
        return "j" in self.flags

    def state(self):
        bits = []
        bits.append("partie en cours" if self.in_game else "en attente")
        if self.locked:
            bits.append("mot de passe")
        if self.joins_restricted:
            bits.append("fermée")
        return ", ".join(bits)


class HWAdminClient:
    """Client protocole minimal, orienté administration."""

    ROOM_FIELDS = 10  # taille d'un bloc roomInfo en protocole >= 60

    def __init__(self, host, port, nick, raw=False, on_event=None):
        self.host = host
        self.port = port
        self.nick = nick
        self.raw = raw
        self.on_event = on_event or (lambda line: print(line))

        self.sock = None
        self.buf = ""
        self.recv_thread = None
        self.stop_flag = threading.Event()
        self.inbox = queue.Queue()      # paquets bruts, pour les attentes ciblées
        self.lock = threading.Lock()

        self.players = {}               # nick -> set de drapeaux
        self.rooms = {}                 # nom  -> Room
        self.is_admin = False
        self.server_version = "?"
        self.motd = ""
        self.logged_in = threading.Event()
        self.fatal = None               # message de BYE le cas échéant

    # ---------------------------------------------------------------- réseau

    def connect(self, timeout=10.0):
        self.sock = socket.create_connection((self.host, self.port), timeout=timeout)
        self.sock.settimeout(None)
        self.recv_thread = threading.Thread(target=self._recv_loop, daemon=True)
        self.recv_thread.start()

        # Le serveur salue en premier : CONNECTED <message> <version serveur>.
        pkt = self._await(lambda p: p[0] in ("CONNECTED", "BYE"), timeout=timeout)
        if pkt[0] == "BYE":
            raise ProtocolError(self._bye_reason(pkt))
        self.server_version = pkt[2] if len(pkt) > 2 else "?"

        self.send(["NICK", self.nick])
        self.send(["PROTO", str(PROTO_VERSION)])

        if not self.logged_in.wait(timeout):
            raise ProtocolError(self.fatal or "pas de réponse du serveur à la connexion")
        if self.fatal:
            raise ProtocolError(self.fatal)

    def _bye_reason(self, pkt):
        reason = pkt[1] if len(pkt) > 1 else "sans motif"
        if "too fast" in reason.lower():
            reason += ("\n  → limite anti-reconnexion du serveur (6 connexions / 10 min "
                       "par machine).\n     Patiente, ou garde une console interactive "
                       "ouverte plutôt que des commandes uniques.")
        return reason

    def send(self, fields):
        if self.raw:
            self.on_event(DIM + ">> " + " | ".join(fields) + RESET)
        data = ("\n".join(fields) + "\n\n").encode("utf-8")
        try:
            self.sock.sendall(data)
        except OSError as exc:
            raise Disconnected(str(exc))

    def close(self):
        self.stop_flag.set()
        if self.sock:
            try:
                self.send(["QUIT", "admin console"])
            except (OSError, Disconnected):
                pass
            try:
                self.sock.shutdown(socket.SHUT_RDWR)
            except OSError:
                pass
            self.sock.close()
            self.sock = None

    def _recv_loop(self):
        while not self.stop_flag.is_set():
            try:
                chunk = self.sock.recv(8192)
            except OSError:
                break
            if not chunk:
                break
            self.buf += chunk.decode("utf-8", errors="replace")
            packets, self.buf = split_packets(self.buf)
            for pkt in packets:
                if self.raw:
                    self.on_event(DIM + "<< " + " | ".join(pkt) + RESET)
                try:
                    self._handle(pkt)
                except Exception as exc:  # un paquet mal formé ne doit pas tuer la console
                    self.on_event(RED + "paquet illisible %r (%s)" % (pkt[:3], exc) + RESET)
                self.inbox.put(pkt)
        self.stop_flag.set()
        self.logged_in.set()            # débloque un connect() en attente
        self.inbox.put(["__DISCONNECTED__"])

    def _await(self, predicate, timeout=5.0):
        """Attend un paquet satisfaisant predicate. Rend le paquet ou lève."""
        deadline = time.monotonic() + timeout
        while True:
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                raise ProtocolError("délai dépassé en attente du serveur")
            try:
                pkt = self.inbox.get(timeout=remaining)
            except queue.Empty:
                raise ProtocolError("délai dépassé en attente du serveur")
            if pkt[0] == "__DISCONNECTED__":
                raise Disconnected(self.fatal or "connexion fermée par le serveur")
            if predicate(pkt):
                return pkt

    def drain(self):
        """Vide la file des paquets déjà traités."""
        while True:
            try:
                self.inbox.get_nowait()
            except queue.Empty:
                return

    # -------------------------------------------------------------- protocole

    def _handle(self, pkt):
        cmd = pkt[0]
        args = pkt[1:]

        if cmd == "PING":
            self.send(["PONG"])

        elif cmd == "LOBBY:JOINED":
            with self.lock:
                first = True
                for nick in args:
                    self.players.setdefault(nick, set())
                    # Au login, le premier nick est le nôtre et la suite est la
                    # liste des présents : ce n'est pas une arrivée à annoncer.
                    if not self.logged_in.is_set() and first:
                        pass
                    elif self.logged_in.is_set():
                        self.on_event(GREEN + "+ %s a rejoint le serveur" % nick + RESET)
                    first = False
            if not self.logged_in.is_set():
                self.logged_in.set()

        elif cmd == "LOBBY:LEFT":
            nick = args[0] if args else "?"
            reason = args[1] if len(args) > 1 else ""
            with self.lock:
                self.players.pop(nick, None)
            self.on_event(YELLOW + "- %s a quitté le serveur (%s)" % (nick, reason) + RESET)

        elif cmd == "CLIENT_FLAGS" and args:
            mode, flags = args[0][0], args[0][1:]
            with self.lock:
                for nick in args[1:]:
                    cur = self.players.setdefault(nick, set())
                    for f in flags:
                        cur.add(f) if mode == "+" else cur.discard(f)
                    if nick == self.nick and "a" in flags:
                        self.is_admin = (mode == "+")

        elif cmd == "ROOMS":
            with self.lock:
                self.rooms.clear()
                for i in range(0, len(args), self.ROOM_FIELDS):
                    block = args[i:i + self.ROOM_FIELDS]
                    if len(block) >= 9:
                        room = Room(block)
                        self.rooms[room.name] = room

        elif cmd == "ROOM" and args:
            action = args[0]
            with self.lock:
                if action == "ADD" and len(args) >= 10:
                    room = Room(args[1:])
                    self.rooms[room.name] = room
                    self.on_event(BLUE + "salle créée : %s (par %s)" % (room.name, room.master) + RESET)
                elif action == "UPD" and len(args) >= 11:
                    old = args[1]
                    room = Room(args[2:])
                    self.rooms.pop(old, None)
                    self.rooms[room.name] = room
                elif action == "DEL" and len(args) >= 2:
                    self.rooms.pop(args[1], None)
                    self.on_event(BLUE + "salle fermée : %s" % args[1] + RESET)

        elif cmd == "CHAT" and len(args) >= 2:
            self.on_event("%s<%s>%s %s" % (CYAN, args[0], RESET, args[1]))

        elif cmd == "SERVER_MESSAGE" and args:
            self.motd = args[0]

        elif cmd == "BYE":
            self.fatal = self._bye_reason(pkt)
            self.logged_in.set()

        elif cmd == "ERROR" and args:
            self.on_event(RED + "erreur serveur : " + args[0] + RESET)

        elif cmd == "WARNING" and args:
            self.on_event(YELLOW + strip_html(args[0]) + RESET)

        elif cmd == "BANLIST":
            self.on_event(format_banlist(args))

    # ----------------------------------------------------- actions d'admin

    def require_admin(self):
        if not self.is_admin:
            raise ProtocolError(
                "cette connexion n'a PAS les droits d'admin.\n"
                "  Le serveur ne les accorde qu'aux connexions venant de la machine "
                "hôte.\n  Lance la console sur le PC serveur (--host 127.0.0.1), ou "
                "passe par un tunnel SSH.")

    def kick(self, nick):
        self.require_admin()
        self.send(["KICK", nick])

    def ban(self, nick, reason, seconds):
        self.require_admin()
        self.send(["BAN", nick, reason, str(seconds)])

    def ban_ip(self, ip, reason, seconds):
        self.require_admin()
        self.send(["BANIP", ip, reason, str(seconds)])

    def ban_nick(self, nick, reason, seconds):
        self.require_admin()
        self.send(["BANNICK", nick, reason, str(seconds)])

    def ban_list(self):
        self.require_admin()
        self.send(["BANLIST"])

    def unban(self, entry):
        self.require_admin()
        self.send(["UNBAN", entry])

    def say(self, message):
        self.require_admin()
        self.send(["CMD", "GLOBAL " + message])

    def set_motd(self, message):
        self.require_admin()
        self.send(["SET_SERVER_VAR", "MOTD_NEW", message])

    def stats(self):
        self.require_admin()
        self.send(["STATS"])

    # --------------------------------------------------------------- rapport

    def snapshot(self):
        with self.lock:
            return dict(self.players), dict(self.rooms)


def strip_html(text):
    """Le serveur renvoie ses stats en HTML ; on en fait du texte lisible."""
    out = text.replace("</td><td>", "  ").replace("</tr>", "\n")
    for tag in ("<table border=1>", "</table>", "<tr>", "<td>", "</td>", "<tr><td>"):
        out = out.replace(tag, "")
    return out.strip()


def format_banlist(args):
    """BANLIST donne 4 champs par bannissement : type, motif, raison, TTL.

    Le serveur les assemble avec des \\n, qui sont justement le séparateur de
    champs du protocole : ils arrivent donc à plat dans le même paquet.
    """
    entries = [a for a in args if a != ""]
    if not entries:
        return "Aucun bannissement actif."
    out = [BOLD + "Bannissements actifs :" + RESET]
    for i in range(0, len(entries), 4):
        chunk = entries[i:i + 4]
        if len(chunk) < 4:
            break
        kind = "IP  " if chunk[0] == "I" else "nick"
        out.append("  %s %-22s %-30s expire dans %s" % (kind, chunk[1], chunk[2], chunk[3]))
    out.append(DIM + "  (« unban <motif> » avec la valeur exacte de la 2e colonne)" + RESET)
    return "\n".join(out)


def format_status(players, rooms, client):
    out = []
    out.append(BOLD + "Serveur %s:%d — version %s" % (client.host, client.port, client.server_version) + RESET)

    out.append("")
    out.append(BOLD + "Joueurs connectés (%d)" % len(players) + RESET)
    if not players:
        out.append("  (personne)")
    for nick in sorted(players, key=str.lower):
        flags = players[nick]
        labels = [FLAG_LABELS[f] for f in sorted(flags) if f in FLAG_LABELS]
        suffix = (DIM + "  [" + ", ".join(labels) + "]" + RESET) if labels else ""
        me = DIM + "  (cette console)" + RESET if nick == client.nick else ""
        out.append("  %s%s%s" % (nick, suffix, me))

    out.append("")
    out.append(BOLD + "Salles (%d)" % len(rooms) + RESET)
    if not rooms:
        out.append("  (aucune)")
    for name in sorted(rooms, key=str.lower):
        r = rooms[name]
        colour = RED if r.in_game else GREEN
        out.append("  %s%s%s  %s%s%s" % (BOLD, name, RESET, colour, r.state(), RESET))
        out.append("    %s joueur(s), %s équipe(s), maître : %s" % (r.players, r.teams, r.master))
        out.append(DIM + "    carte %s | script %s | schéma %s | armes %s | protocole %s"
                   % (r.map, r.script, r.scheme, r.ammo, r.proto) + RESET)
    if rooms:
        # Le serveur ne rediffuse pas la fiche d'une salle quand un joueur y
        # entre ou en sort : seuls l'ajout d'équipe, le début et la fin de
        # manche la rafraîchissent. « refresh » force une vue à jour.
        out.append(DIM + "  (compteurs figés entre deux évènements de salle — "
                         "« refresh » pour une vue à jour)" + RESET)
    return "\n".join(out)


# ----------------------------------------------------------------- interactif

HELP = """\
Commandes :
  status | s          joueurs connectés et salles en cours
  refresh | r         reprend une vue neuve du serveur puis l'affiche
  players             joueurs seulement
  rooms               salles seulement
  kick <nick>         éjecte un joueur (ban IP de 60 s appliqué par le serveur)
  ban <nick> <sec> [motif]      bannit l'IP du joueur connecté
  banip <ip> <sec> [motif]      bannit une IP (motif = expression régulière)
  bannick <nick> <sec> [motif]  bannit un pseudo (expression régulière)
  banlist             liste des bannissements actifs
  unban <entrée>      lève un bannissement (valeur exacte affichée par banlist)
  say <message>       annonce à tout le serveur
  motd <message>      change le message d'accueil
  stats               répartition des clients et salles par version
  raw <cmd> [args]    envoie une commande protocole brute
  trace               affiche/masque le protocole brut
  help | ?            cette aide
  quit | exit         quitte la console (le serveur continue de tourner)
"""


class Console:
    def __init__(self, client):
        self.client = client
        self.prompt = BOLD + "hw> " + RESET
        self.running = True

    def emit(self, line):
        """Affiche un évènement sans casser la ligne de saisie en cours."""
        try:
            import readline
            buf = readline.get_line_buffer()
        except Exception:
            buf = ""
        sys.stdout.write("\r\033[K" + line + "\n")
        if buf:
            sys.stdout.write(self.prompt + buf)
        else:
            sys.stdout.write(self.prompt)
        sys.stdout.flush()

    def run(self):
        c = self.client
        print(format_status(*c.snapshot(), client=c))
        print()
        if c.is_admin:
            print(GREEN + "Droits d'administrateur accordés." + RESET)
        else:
            print(RED + "ATTENTION : pas de droits d'admin sur cette connexion "
                  "(le serveur ne les donne qu'en local)." + RESET)
        print(DIM + "« help » pour la liste des commandes, « quit » pour sortir." + RESET)
        print()

        while self.running:
            try:
                line = input(self.prompt)
            except (EOFError, KeyboardInterrupt):
                print()
                break
            if c.stop_flag.is_set():
                print(RED + "connexion perdue : " + (c.fatal or "fermée par le serveur") + RESET)
                break
            line = line.strip()
            if not line:
                continue
            try:
                self.dispatch(line)
            except ProtocolError as exc:
                print(RED + str(exc) + RESET)
            except Disconnected as exc:
                print(RED + "connexion perdue : %s" % exc + RESET)
                break

    def dispatch(self, line):
        c = self.client
        try:
            parts = shlex.split(line)
        except ValueError:
            parts = line.split()
        cmd, args = parts[0].lower(), parts[1:]

        if cmd in ("quit", "exit"):
            self.running = False
        elif cmd in ("help", "?"):
            print(HELP)
        elif cmd in ("status", "s"):
            print(format_status(*c.snapshot(), client=c))
        elif cmd in ("refresh", "r"):
            print(format_status(*self.reconnect().snapshot(), client=self.client))
        elif cmd == "players":
            players, _ = c.snapshot()
            print(format_status(players, {}, c))
        elif cmd == "rooms":
            _, rooms = c.snapshot()
            print(format_status({}, rooms, c))
        elif cmd == "trace":
            c.raw = not c.raw
            print("trace protocole : " + ("activée" if c.raw else "désactivée"))
        elif cmd == "kick":
            self.need(args, 1, "kick <nick>")
            c.kick(args[0])
            print("KICK envoyé pour %s" % args[0])
        elif cmd == "ban":
            self.need(args, 2, "ban <nick> <secondes> [motif]")
            c.ban(args[0], " ".join(args[2:]) or "banni par l'administrateur", int(args[1]))
            print("BAN envoyé pour %s (%s s)" % (args[0], args[1]))
        elif cmd == "banip":
            self.need(args, 2, "banip <ip> <secondes> [motif]")
            c.ban_ip(args[0], " ".join(args[2:]) or "banni par l'administrateur", int(args[1]))
            print("BANIP envoyé pour %s (%s s)" % (args[0], args[1]))
        elif cmd == "bannick":
            self.need(args, 2, "bannick <nick> <secondes> [motif]")
            c.ban_nick(args[0], " ".join(args[2:]) or "banni par l'administrateur", int(args[1]))
            print("BANNICK envoyé pour %s (%s s)" % (args[0], args[1]))
        elif cmd == "banlist":
            c.ban_list()
        elif cmd == "unban":
            self.need(args, 1, "unban <entrée>")
            c.unban(args[0])
            print("UNBAN envoyé pour %s" % args[0])
        elif cmd == "say":
            self.need(args, 1, "say <message>")
            c.say(" ".join(args))
        elif cmd == "motd":
            self.need(args, 1, "motd <message>")
            c.set_motd(" ".join(args))
            print("message d'accueil mis à jour")
        elif cmd == "stats":
            c.stats()
        elif cmd == "raw":
            self.need(args, 1, "raw <commande> [args...]")
            c.send(args)
        else:
            print("commande inconnue : %s (« help » pour la liste)" % cmd)

    def reconnect(self):
        """Rouvre une connexion : c'est le seul moyen d'obtenir une photo à jour.

        Le serveur ne répond qu'une fois à la commande LIST par connexion
        (hasAskedList, gameServer/HWProtoLobbyState.hs).
        """
        old = self.client
        fresh = HWAdminClient(old.host, old.port, old.nick, raw=old.raw,
                              on_event=self.emit)
        old.close()
        time.sleep(0.2)  # laisser le serveur enregistrer le départ du pseudo
        fresh.connect()
        self.client = fresh
        return fresh

    @staticmethod
    def need(args, n, usage):
        if len(args) < n:
            raise ProtocolError("usage : " + usage)


# ------------------------------------------------------------------ one-shot

def run_oneshot(client, argv):
    cmd, args = argv[0].lower(), argv[1:]

    if cmd in ("status", "list", "s"):
        print(format_status(*client.snapshot(), client=client))
        return 0
    if cmd == "players":
        print(format_status(client.snapshot()[0], {}, client))
        return 0
    if cmd == "rooms":
        print(format_status({}, client.snapshot()[1], client))
        return 0

    if cmd == "watch":
        print(format_status(*client.snapshot(), client=client))
        print()
        print(DIM + "Écoute des évènements (Ctrl-C pour sortir)…" + RESET)
        try:
            while not client.stop_flag.wait(0.5):
                pass
        except KeyboardInterrupt:
            print()
        return 0

    # Commandes d'action : on laisse au serveur le temps de répondre avant de
    # couper, sinon on rate le message d'erreur ou la liste demandée.
    client.drain()
    if cmd == "kick":
        need(args, 1, "kick <nick>")
        client.kick(args[0])
    elif cmd == "ban":
        need(args, 2, "ban <nick> <secondes> [motif]")
        client.ban(args[0], " ".join(args[2:]) or "banni par l'administrateur", int(args[1]))
    elif cmd == "banip":
        need(args, 2, "banip <ip> <secondes> [motif]")
        client.ban_ip(args[0], " ".join(args[2:]) or "banni par l'administrateur", int(args[1]))
    elif cmd == "bannick":
        need(args, 2, "bannick <nick> <secondes> [motif]")
        client.ban_nick(args[0], " ".join(args[2:]) or "banni par l'administrateur", int(args[1]))
    elif cmd == "banlist":
        client.ban_list()
    elif cmd == "unban":
        need(args, 1, "unban <entrée>")
        client.unban(args[0])
    elif cmd == "say":
        need(args, 1, "say <message>")
        client.say(" ".join(args))
    elif cmd == "motd":
        need(args, 1, "motd <message>")
        client.set_motd(" ".join(args))
    elif cmd == "stats":
        client.stats()
    elif cmd == "raw":
        need(args, 1, "raw <commande> [args...]")
        client.send(args)
    else:
        print("commande inconnue : %s" % cmd, file=sys.stderr)
        print(HELP, file=sys.stderr)
        return 2

    time.sleep(0.8)
    return 0


def need(args, n, usage):
    if len(args) < n:
        raise ProtocolError("usage : " + usage)


def main():
    parser = argparse.ArgumentParser(
        description="Console d'administration d'un serveur Hedgewars.",
        epilog="Sans commande : console interactive. « help » y liste les commandes.")
    parser.add_argument("--host", default=DEFAULT_HOST,
                        help="hôte du serveur (défaut %s ; les droits d'admin "
                             "ne sont accordés qu'en local)" % DEFAULT_HOST)
    parser.add_argument("--port", type=int, default=DEFAULT_PORT,
                        help="port du serveur (défaut %d)" % DEFAULT_PORT)
    parser.add_argument("--nick", default=DEFAULT_NICK,
                        help="pseudo de la console (défaut %s)" % DEFAULT_NICK)
    parser.add_argument("--raw", action="store_true",
                        help="trace le protocole brut dans les deux sens")
    parser.add_argument("command", nargs="*",
                        help="commande à exécuter puis sortir (status, kick, ban…)")
    opts = parser.parse_args()

    interactive = not opts.command
    console = None

    def on_event(line):
        if console is not None:
            console.emit(line)
        else:
            print(line)

    client = HWAdminClient(opts.host, opts.port, opts.nick, raw=opts.raw,
                           on_event=on_event)
    try:
        client.connect()
    except (ProtocolError, Disconnected) as exc:
        print(RED + "Connexion impossible : %s" % exc + RESET, file=sys.stderr)
        return 1
    except OSError as exc:
        print(RED + "Connexion impossible à %s:%d : %s" % (opts.host, opts.port, exc) + RESET,
              file=sys.stderr)
        print(DIM + "Le serveur tourne-t-il ? (~/hedgewars-server/status.sh)" + RESET,
              file=sys.stderr)
        return 1

    try:
        if interactive:
            console = Console(client)
            console.run()
            return 0
        return run_oneshot(client, opts.command)
    except (ProtocolError, Disconnected) as exc:
        print(RED + str(exc) + RESET, file=sys.stderr)
        return 1
    except KeyboardInterrupt:
        return 130
    finally:
        # « refresh » remplace la connexion : fermer celle qui est active.
        (console.client if console else client).close()


if __name__ == "__main__":
    sys.exit(main())
