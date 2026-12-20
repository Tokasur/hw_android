#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Vérifie qu'un serveur Hedgewars local fonctionne comme attendu.

Se connecte au serveur avec plusieurs faux clients et exerce le lobby, les
salles, le kick, les bannissements, l'annonce globale et la cohabitation de deux
versions de protocole. Ne touche à rien d'autre que le serveur visé.

    ./selftest.py                    teste 127.0.0.1:46631
    ./selftest.py --lan-ip <adresse>  si la détection automatique se trompe

L'adresse LAN sert à jouer le rôle d'un client « distant » : le serveur
n'accorde les droits d'admin qu'aux connexions venant de 127.0.0.1, donc c'est
le seul moyen de tester ce que voit un vrai joueur du réseau.
"""

import argparse
import importlib.util
import os
import subprocess
import sys
import time

HERE = os.path.dirname(os.path.abspath(__file__))
spec = importlib.util.spec_from_file_location("hwadmin", os.path.join(HERE, "hw-admin.py"))
hwadmin = importlib.util.module_from_spec(spec)
spec.loader.exec_module(hwadmin)

GREEN, RED, DIM, RESET = "\033[32m", "\033[31m", "\033[2m", "\033[0m"

results = []


def check(label, ok, detail=""):
    results.append(ok)
    mark = GREEN + "OK   " + RESET if ok else RED + "ECHEC" + RESET
    print("[%s] %s%s" % (mark, label, (DIM + "  — " + detail + RESET) if detail else ""))


def default_lan_ip():
    try:
        out = subprocess.check_output(
            ["ip", "-4", "-o", "addr", "show", "scope", "global"], text=True)
        return out.split()[3].split("/")[0]
    except Exception:
        return None


def main():
    parser = argparse.ArgumentParser(description=__doc__,
                                     formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--host", default="127.0.0.1")
    parser.add_argument("--port", type=int, default=46631)
    parser.add_argument("--lan-ip", default=default_lan_ip(),
                        help="adresse du PC sur le réseau local (détectée automatiquement)")
    opts = parser.parse_args()

    lan = opts.lan_ip
    if not lan:
        print(RED + "Impossible de déterminer l'IP locale ; passe --lan-ip." + RESET)
        return 2

    def player(nick, host=opts.host, proto=60):
        events = []
        c = hwadmin.HWAdminClient(host, opts.port, nick, on_event=events.append)
        hwadmin.PROTO_VERSION = proto
        c.connect()
        c.events = events
        return c

    def room_of(client, name):
        return client.snapshot()[1].get(name)

    opened = []

    def track(c):
        opened.append(c)
        return c

    try:
        print("=== 1. Connexion et droits ===")
        admin = track(player("admin"))
        check("console locale connectée", admin.logged_in.is_set())
        check("droits d'admin accordés en local", admin.is_admin)

        remote = track(player("joueur-lan", host=lan))
        check("connexion acceptée depuis %s" % lan, remote.logged_in.is_set())
        check("PAS de droits d'admin depuis le réseau", not remote.is_admin,
              "sinon n'importe qui sur le LAN serait administrateur")

        print("\n=== 2. Lobby et salles ===")
        p1 = track(player("joueur1", host=lan))
        p2 = track(player("joueur2", host=lan))
        time.sleep(0.4)
        players = admin.snapshot()[0]
        check("les joueurs apparaissent dans le lobby",
              "joueur1" in players and "joueur2" in players,
              "vus : " + ", ".join(sorted(players)))

        p1.send(["CREATE_ROOM", "Salle de test"])
        time.sleep(0.5)
        check("la salle créée est visible", room_of(admin, "Salle de test") is not None)
        check("le maître de salle est joueur1",
              room_of(admin, "Salle de test").master == "joueur1")

        p2.send(["JOIN_ROOM", "Salle de test"])
        time.sleep(0.5)
        # Le serveur ne rediffuse pas la fiche d'une salle sur une simple entrée :
        # seule une connexion neuve voit le compteur à jour (cf. « refresh »).
        fresh = player("verif")
        check("une vue neuve compte bien 2 joueurs",
              room_of(fresh, "Salle de test").players == "2",
              "compte : %s" % room_of(fresh, "Salle de test").players)
        fresh.close()

        print("\n=== 3. Bannissements ===")
        admin.ban_nick("banni.*", "selftest", 120)
        time.sleep(0.4)
        try:
            # Le serveur Rust ne refuse pas un pseudo banni : il l'échange
            # contre un pseudo d'invité tiré au hasard.
            intrus = player("banni-test", host=lan)
            time.sleep(0.4)
            vus = admin.snapshot()[0]
            check("un pseudo banni est remplacé par un pseudo d'invité",
                  "banni-test" not in vus, "vus : " + ", ".join(sorted(vus)))
            intrus.close()
        except Exception as exc:
            check("un pseudo banni est remplacé par un pseudo d'invité", False,
                  str(exc).split("\n")[0])

        admin.drain()
        admin.ban_list()
        try:
            pkt = admin._await(lambda p: p[0] == "BANLIST", timeout=3)
            check("BANLIST liste le bannissement", "banni.*" in pkt, " / ".join(pkt[1:4]))
        except Exception as exc:
            check("BANLIST liste le bannissement", False, str(exc))

        admin.unban("banni.*")
        time.sleep(0.4)
        try:
            revenu = player("banni-test", host=lan)
            time.sleep(0.4)
            check("après UNBAN le joueur garde son pseudo",
                  "banni-test" in admin.snapshot()[0])
            revenu.close()
        except Exception as exc:
            check("après UNBAN le joueur garde son pseudo", False, str(exc).split("\n")[0])

        print("\n=== 4. Kick ===")
        admin.kick("joueur2")
        time.sleep(0.8)
        check("joueur2 est déconnecté", p2.stop_flag.is_set() or p2.fatal is not None,
              "motif : %s" % (p2.fatal or "socket fermée"))
        check("joueur2 a disparu du lobby", "joueur2" not in admin.snapshot()[0])
        # Un kick pose un ban de 60 s sur l'IP visée : on le lève pour la suite.
        admin.drain()
        admin.ban_list()
        try:
            pkt = admin._await(lambda p: p[0] == "BANLIST", timeout=3)
            check("le kick a posé un ban IP de 60 s", lan in pkt, " / ".join(pkt[1:4]))
        except Exception as exc:
            check("le kick a posé un ban IP de 60 s", False, str(exc))
        admin.unban(lan)

        print("\n=== 5. Annonce globale ===")
        p1.events.clear()
        admin.say("message du selftest")
        time.sleep(0.6)
        check("l'annonce atteint les joueurs",
              any("message du selftest" in e for e in p1.events))

        print("\n=== 6. Cohabitation de deux versions ===")
        v59 = track(player("client-1.0.0", host=lan, proto=59))
        v59.send(["CREATE_ROOM", "Salle v1.0.0"])
        time.sleep(0.6)
        spect = track(player("spectateur", host=lan, proto=60))
        salle59 = room_of(spect, "Salle v1.0.0")
        check("une salle 1.0.0 coexiste avec les salles 1.1.0", salle59 is not None)
        check("elle est annoncée en protocole 59", salle59 is not None and salle59.proto == "59",
              "annoncé : %s" % (salle59.proto if salle59 else "?"))
        spect.events.clear()
        spect.send(["JOIN_ROOM", "Salle v1.0.0"])
        time.sleep(0.8)
        check("un client 1.1.0 ne peut pas rejoindre une salle 1.0.0",
              any("incompatible" in e.lower() for e in spect.events))

    finally:
        for c in opened:
            try:
                c.close()
            except Exception:
                pass

    print()
    failed = results.count(False)
    print("%d tests, %d échec(s)" % (len(results), failed))
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
