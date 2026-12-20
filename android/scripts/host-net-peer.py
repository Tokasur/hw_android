#!/usr/bin/env python3
"""A desktop player for network tests: joins a room and plays a real match.

Sits down in a room on a Hedgewars server with one bot team, then runs the
desktop engine built by host-replay-loop.sh against whoever else is there,
relaying frames exactly as the desktop frontend does. Its engine checks the
other side's checksum at the end of every turn, so "desync=0" here means both
machines computed the same match.

    host-net-peer.py --room "My room" [--server 127.0.0.1:46631] [--nick pc]

Only plain rooms are supported: no scripted style, no hand-drawn map.
Exit status is 0 only for a match that ran at least one turn without desync.
"""
import argparse
import base64
import hashlib
import os
import shutil
import socket
import subprocess
import sys
import threading
import time

HERE = os.path.dirname(os.path.abspath(__file__))
REPO = os.path.dirname(os.path.dirname(HERE))
BUILD = os.path.join(REPO, "android", "native", "host-engine-sync")

# Team.COLORS / HW_TEAMCOLOR_ARRAY
COLORS = [0xff0204, 0x4980c1, 0x1de6ba, 0xb541ef, 0xe55bb0,
          0x20bf00, 0xfe8b0e, 0x8f5902, 0xffff01]

# Scheme fields 1..25, in protocol order, and the game flag each one sets.
FLAGS = [0x1000, 0x10, 0x4, 0x8, 0x20, 0x40, 0x80, 0x100, 0x200, 0x400, 0x800,
         0x2000, 0x4000, 0x8000, 0x10000, 0x20000, 0x40000, 0x80000, 0x100000,
         0x200000, 0x400000, 0x800000, 0x1000000, 0x2000000, 0x4000000]
SHARED_AMMO, PER_HOG_AMMO = 0x10000, 0x400000

# Scheme fields 26..43: engine variable and multiplier.
VALUES = [("damagepct", 1), ("turntime", 1000), ("inithealth", 1), ("sd_turns", 1),
          ("casefreq", 1), ("minestime", 1000), ("minesnum", 1), ("minedudpct", 1),
          ("explosives", 1), ("airmines", 1), ("sentries", 1), ("healthprob", 1),
          ("hcaseamount", 1), ("waterrise", 1), ("healthdec", 1), ("ropepct", 1),
          ("getawaytime", 1), ("worldedge", 1)]

# Engine frames meant for the frontend, never for the other players.
CONTROL = set(b"?CEiQqmHVvWeo~")


def log(msg):
    print(time.strftime("%H:%M:%S"), msg, flush=True)


def frame(msg):
    data = msg.encode()
    assert len(data) <= 255, msg[:40]
    return bytes([len(data)]) + data


class Peer:
    def __init__(self, a):
        self.a = a
        self.cfg = {}
        self.teams = []
        self.engine_conn = None
        self.pending = []           # frames received before the engine connects
        self.lock = threading.Lock()
        self.sent = self.received = 0
        self.over = threading.Event()
        self.error = None
        self.finished = False
        host, port = a.server.rsplit(":", 1)
        self.sock = socket.create_connection((host, int(port)), 10)
        self.sock.settimeout(None)

    def send(self, *fields):
        self.sock.sendall(("\n".join(map(str, fields)) + "\n\n").encode())

    # --- server side ---------------------------------------------------------

    def run(self):
        buf = b""
        while not self.over.is_set():
            chunk = self.sock.recv(65536)
            if not chunk:
                self.error = self.error or "server closed the connection"
                break
            buf += chunk
            while b"\n\n" in buf:
                packet, buf = buf.split(b"\n\n", 1)
                fields = packet.decode("utf-8", "replace").lstrip("\n").split("\n")
                if fields[0]:
                    self.handle(fields[0], fields[1:])
        self.over.set()

    def handle(self, cmd, args):
        a = self.a
        if cmd == "PING":
            self.send("PONG")
        elif cmd == "CONNECTED":
            self.send("NICK", a.nick)
            self.send("PROTO", a.proto)
        elif cmd == "LOBBY:JOINED" and a.nick in args:
            self.send("JOIN_ROOM", a.room)
        elif cmd == "JOINED" and a.nick in args:
            log(f"in room {a.room!r}")
            hogs = [x for i in range(8) for x in (f"Bot {i + 1}", "NoHat")]
            self.send("ADD_TEAM", a.team, 1, "Statue", "Castle", "Default",
                      "hedgewars", a.difficulty, *hogs)
        elif cmd == "CFG":
            if args[0] == "FULLMAPCONFIG":
                for key, value in zip(("FEATURE_SIZE", "MAP", "MAPGEN", "MAZE_SIZE",
                                       "SEED", "TEMPLATE"), args[1:]):
                    self.cfg[key] = [value]
            else:
                self.cfg[args[0]] = args[1:]
        elif cmd == "ADD_TEAM":
            self.teams.append(dict(
                name=args[0], grave=args[1], fort=args[2], voice=args[3],
                flag=args[4], owner=args[5], difficulty=args[6],
                hogs=list(zip(args[7::2], args[8::2])), color=0, count=4))
        elif cmd == "TEAM_ACCEPTED":
            self.teams.append(dict(
                name=args[0], grave="Statue", fort="Castle", voice="Default",
                flag="hedgewars", owner=a.nick, difficulty=a.difficulty,
                hogs=[(f"Bot {i + 1}", "NoHat") for i in range(8)], color=0, count=4))
            log("team accepted, ready")
            self.send("TOGGLE_READY")
        elif cmd == "TEAM_COLOR":
            self.team(args[0])["color"] = int(args[1])
        elif cmd == "HH_NUM":
            self.team(args[0])["count"] = int(args[1])
        elif cmd == "REMOVE_TEAM":
            self.teams = [t for t in self.teams if t["name"] != args[0]]
        elif cmd == "RUN_GAME":
            log("match starts: " + ", ".join(
                f"{t['name']} ({t['owner']}, x{t['count']})" for t in self.teams))
            threading.Thread(target=self.play, args=(self.config(),), daemon=True).start()
        elif cmd == "EM":
            for part in args:
                self.to_engine(base64.b64decode(part))
        elif cmd in ("WARNING", "ERROR", "NOTICE", "BYE", "KICKED", "ROOMABANDONED"):
            log(f"server: {cmd} {' / '.join(args)}")
            if cmd in ("BYE", "KICKED", "ROOMABANDONED"):
                self.error = self.error or cmd
                self.over.set()

    def team(self, name):
        return next((t for t in self.teams if t["name"] == name), {})

    # --- engine side ---------------------------------------------------------

    def config(self):
        c = {k: (v[0] if v else "") for k, v in self.cfg.items()}
        if c.get("SCRIPT", "Normal") != "Normal":
            raise SystemExit(f"scripted style not supported: {c['SCRIPT']}")
        scheme, ammo = self.cfg["SCHEME"], self.cfg["AMMO"][1]
        flags = sum(f for f, v in zip(FLAGS, scheme[1:26]) if v not in ("false", "0", ""))
        cmds = ["TN"]
        if not c["MAP"].startswith("+"):
            cmds.append(f"emap {c['MAP']}")
        cmds += [f"etheme {c['THEME']}", f"eseed {c['SEED']}", f"e$gmflags {flags}"]
        cmds += [f"e${n} {int(v) * m}" for (n, m), v in zip(VALUES, scheme[26:44])]
        cmds += [f"e$template_filter {c['TEMPLATE']}",
                 f"e$feature_size {c['FEATURE_SIZE']}", f"e$mapgen {c['MAPGEN']}",
                 f"e$scriptparam {scheme[44].lstrip('!')}"]
        if c["MAPGEN"] in ("1", "2"):
            cmds.append(f"e$maze_size {c['MAZE_SIZE']}")
        n = len(ammo) // 4
        for t in self.teams:
            for i, kind in enumerate(("loadt", "prob", "delay", "reinf")):
                cmds.append(f"eamm{kind} {ammo[i * n:(i + 1) * n]}")
            if flags & SHARED_AMMO or not flags & PER_HOG_AMMO:
                cmds.append("eammstore")
            owner = hashlib.md5(t["owner"].encode()).hexdigest()
            cmds.append(f"eaddteam {owner} {COLORS[t['color']]} {t['name']}")
            if t["owner"] != self.a.nick:
                cmds.append("erdriven")
            cmds += [f"egrave {t['grave']}", f"efort {t['fort']}",
                     f"evoicepack {t['voice']}", f"eflag {t['flag']}",
                     f"eowner {t['owner']}"]
            for name, hat in t["hogs"][:t["count"]]:
                cmds += [f"eaddhh {t['difficulty']} {scheme[28]} {name}", f"ehat {hat}"]
        return cmds

    def to_engine(self, data):
        self.received += 1
        with self.lock:
            if self.engine_conn is None:
                self.pending.append(data)
            else:
                try:
                    self.engine_conn.sendall(data)
                except OSError:
                    pass

    def play(self, config):
        prefix = self.a.work
        shutil.rmtree(prefix, ignore_errors=True)
        os.makedirs(prefix)
        srv = socket.socket()
        srv.bind(("127.0.0.1", 0))
        srv.listen(1)
        srv.settimeout(60)
        env = dict(os.environ, LD_LIBRARY_PATH=BUILD)
        if not self.a.show:
            env["SDL_VIDEODRIVER"] = os.environ.get("SDL_VIDEODRIVER", "offscreen")
        proc = subprocess.Popen(
            [os.path.join(BUILD, "hwengine"), "--internal",
             "--port", str(srv.getsockname()[1]),
             "--prefix", os.path.join(REPO, "share", "hedgewars", "Data"),
             "--user-prefix", prefix, "--locale", self.a.locale,
             "--nosound", "--nomusic", "--width", "800", "--height", "480"],
            stdout=open(os.path.join(prefix, "engine.out"), "w"),
            stderr=subprocess.STDOUT, env=env)
        try:
            conn, _ = srv.accept()
            buf = b""
            while True:
                chunk = conn.recv(65536)
                if not chunk:
                    break
                buf += chunk
                out = b""
                while buf and len(buf) > buf[0]:
                    size = buf[0]
                    payload, raw, buf = buf[1:1 + size], buf[:1 + size], buf[1 + size:]
                    if not payload:
                        continue
                    kind = payload[0]
                    if kind == ord("?"):
                        conn.sendall(frame("!"))
                    elif kind == ord("C"):
                        conn.sendall(b"".join(map(frame, config)))
                        with self.lock:
                            for data in self.pending:
                                conn.sendall(data)
                            self.pending = []
                            self.engine_conn = conn
                    elif kind == ord("E"):
                        self.error = payload[1:].decode("utf-8", "replace").strip()
                    elif kind == ord("q"):
                        self.finished = True
                    elif kind not in CONTROL:
                        out += raw
                if out:
                    self.sent += 1
                    self.send("EM", base64.b64encode(out).decode())
        except OSError as exc:
            self.error = self.error or str(exc)
        finally:
            if proc.poll() is None:
                try:
                    proc.wait(15)
                except subprocess.TimeoutExpired:
                    proc.kill()
            try:
                self.send("ROUNDFINISHED", 1 if self.finished else 0)
            except OSError:
                pass
            self.over.set()


def main():
    p = argparse.ArgumentParser(description=__doc__,
                                formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--server", default="127.0.0.1:46631")
    p.add_argument("--room", required=True)
    p.add_argument("--nick", default="pc")
    p.add_argument("--team", default="Bots PC")
    p.add_argument("--difficulty", type=int, default=3, help="1 (strongest) to 5")
    p.add_argument("--proto", type=int, default=1060,
                   help="version to announce: 1060 for Android rooms, 60 for desktop ones")
    p.add_argument("--locale", default="en.txt")
    p.add_argument("--timeout", type=int, default=900)
    p.add_argument("--show", action="store_true", help="show the engine window")
    p.add_argument("--work", default=os.path.join(BUILD, "work", "net-peer"))
    a = p.parse_args()

    peer = Peer(a)
    threading.Thread(target=peer.run, daemon=True).start()
    if not peer.over.wait(a.timeout):
        peer.error = "timeout"

    path = os.path.join(a.work, "Logs", "game0.log")
    text = open(path, errors="replace").read() if os.path.exists(path) else ""
    turns, desync = text.count("Next turn"), text.count("Desync detected")
    log(f"finished={peer.finished} turns={turns} desync={desync} "
        f"sent={peer.sent} received={peer.received} error={peer.error}")
    log(f"engine log: {path}")
    return 0 if turns and not desync and not peer.error else 1


if __name__ == "__main__":
    sys.exit(main())
