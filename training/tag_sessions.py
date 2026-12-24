"""Tag recording sessions once (dart set, camera angle, board) and report which test combinations the data covers.

    python tag_sessions.py            # opens http://localhost:8765 : a few photos per session, tag them, Save
    python tag_sessions.py --report   # coverage of dart set x angle, seen-by-model vs unseen, and what is missing
Photos are grouped into sessions by file-name time (a gap over --gap minutes starts a new session). Tags go to
models/session_tags.json keyed by session id, so re-running keeps them. "Seen" means the shipped model trained on the session;
the default guess is: Holdout*, the phone photos and Training201226-5 (the part not in -5-train) are unseen, the rest is seen.
Experimental tooling, touches no model.
"""
import argparse
import collections
import datetime as dt
import glob
import html
import json
import os
import re
import statistics
import sys
import urllib.parse
from http.server import BaseHTTPRequestHandler, HTTPServer

import cv2
import numpy as np

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
TAGS = os.path.join(ROOT, "models", "session_tags.json")
PHONE = r"D:\darts\phonedata\t1\Training"
NAME = re.compile(r"(\d{8})-(\d{6})")
SKIP = {"TrainingV3", "Training201226-5-train"}  # duplicates of the others


def collect():
    """{file name: {path, time, folder, seen}} with duplicates by name removed (first folder wins)."""
    folders = [d for d in sorted(glob.glob(os.path.join(ROOT, "Screenshots", "*"))) if os.path.basename(d) not in SKIP]
    folders.append(PHONE)
    train5 = {os.path.basename(p) for p in glob.glob(os.path.join(ROOT, "Screenshots", "Training201226-5-train", "**", "*.jp*g"), recursive=True)}
    files = {}
    for d in folders:
        tag = "phone" if d == PHONE else os.path.basename(d)
        for p in glob.glob(os.path.join(d, "**", "*.jp*g"), recursive=True):
            n = os.path.basename(p)
            m = NAME.match(n)
            if not m or n in files:
                continue
            seen = not (tag.startswith("Holdout") or tag == "phone" or (tag == "Training201226-5" and n not in train5))
            files[n] = {"path": p, "time": dt.datetime.strptime(m.group(1) + m.group(2), "%Y%m%d%H%M%S"), "folder": tag, "seen": seen}
    return files


def labels_of(path):
    try:
        with open(path[:-4] + ".labels.json", encoding="utf-8") as f:
            return json.load(f)
    except (OSError, ValueError):
        return {}


def sessions(files, gap_min):
    order = sorted(files, key=lambda n: files[n]["time"])
    out, cur, last = [], [], None
    for n in order:
        t = files[n]["time"]
        if cur and (files[cur[-1]]["seen"] != files[n]["seen"] or (t - last).total_seconds() > gap_min * 60):
            out.append(cur)
            cur = []
        cur.append(n)
        last = t
    if cur:
        out.append(cur)
    result = []
    for names in out:
        first = files[names[0]]
        result.append({"id": f"{first['time']:%Y%m%d-%H%M}-{'S' if first['seen'] else 'U'}", "files": names,
                       "seen": first["seen"], "folders": sorted({files[n]["folder"] for n in names})})
    return result


def view_signature(files, names):
    """Median corner-quad shape of a session: horizontal/vertical extent ratio (1 = square-on, lower = more oblique) and board size in px."""
    r, s = [], []
    for n in names[::max(1, len(names) // 12)]:
        c = labels_of(files[n]["path"]).get("corners")
        if not c or len(c) < 4:
            continue
        c = np.array(c, float).reshape(-1, 2)
        v, h = np.linalg.norm(c[0] - c[1]), np.linalg.norm(c[2] - c[3])
        if v > 0:
            r.append(h / v)
            s.append(v)
    return (round(float(statistics.median(r)), 2), round(float(statistics.median(s)))) if r else (None, None)


def dart_count(files, names):
    return sum(len(labels_of(files[n]["path"]).get("darts") or []) for n in names)


STATS = os.path.join(ROOT, "models", "session_stats.json")
_stats = None


def stats(files, s):
    """(view ratio, board px, labelled darts) of a session; the slow label reading is cached in models/session_stats.json."""
    global _stats
    if _stats is None:
        try:
            with open(STATS, encoding="utf-8") as f:
                _stats = json.load(f)
        except (OSError, ValueError):
            _stats = {}
    key = f"{s['id']}:{len(s['files'])}"
    if key not in _stats:
        _stats[key] = list(view_signature(files, s["files"])) + [dart_count(files, s["files"])]
        os.makedirs(os.path.dirname(STATS), exist_ok=True)
        with open(STATS, "w", encoding="utf-8") as f:
            json.dump(_stats, f)
    return _stats[key]


def load_tags():
    if os.path.exists(TAGS):
        with open(TAGS, encoding="utf-8") as f:
            return json.load(f)
    return {}


def page(files, sess, tags):
    vals = {k: sorted({t.get(k, "") for t in tags.values()} - {""}) for k in ("dart_set", "angle", "board")}
    lists = "".join(f"<datalist id='{k}'>" + "".join(f"<option value='{html.escape(v)}'>" for v in vs) + "</datalist>" for k, vs in vals.items())
    rows = []
    for s in sess:
        t = tags.get(s["id"], {})
        ratio, size, ndarts = stats(files, s)
        step = max(1, len(s["files"]) // 6)
        imgs = "".join(f"<img src='/img?f={urllib.parse.quote(n)}' width=240>" for n in s["files"][::step][:6])
        first, last = files[s["files"][0]]["time"], files[s["files"][-1]]["time"]
        fields = "".join(f"<label>{k} <input list='{k}' name='{k}__{s['id']}' value='{html.escape(t.get(k, ''))}'></label> " for k in ("dart_set", "angle", "board"))
        rows.append(f"<div class=s><b>{s['id']}</b> {first:%Y-%m-%d %H:%M}-{last:%H:%M} {len(s['files'])} photos, {ndarts} labelled darts, "
                    f"{'seen by shipped model' if s['seen'] else 'UNSEEN'}, folders {','.join(s['folders'])}, view ratio {ratio} board {size}px<br>{imgs}<br>{fields}"
                    f"<label>notes <input name='notes__{s['id']}' value='{html.escape(t.get('notes', ''))}' size=30></label><hr></div>")
    return ("<html><body style='background:#222;color:#ddd;font:14px sans-serif'><form method=post action=/save>"
            f"<button style='position:sticky;top:0;font-size:18px'>Save all tags</button>{lists}{''.join(rows)}</form></body></html>")


def serve(files, sess, port):
    cache = {}

    class H(BaseHTTPRequestHandler):
        def log_message(self, *a):
            pass

        def do_GET(self):
            u = urllib.parse.urlparse(self.path)
            if u.path == "/img":
                n = urllib.parse.parse_qs(u.query)["f"][0]
                if n not in cache:
                    img = cv2.imread(files[n]["path"])
                    cache[n] = cv2.imencode(".jpg", cv2.resize(img, (480, round(480 * img.shape[0] / img.shape[1]))))[1].tobytes()
                self.send_response(200)
                self.send_header("Content-Type", "image/jpeg")
                self.end_headers()
                self.wfile.write(cache[n])
                return
            body = page(files, sess, load_tags()).encode()
            self.send_response(200)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.end_headers()
            self.wfile.write(body)

        def do_POST(self):
            q = urllib.parse.parse_qs(self.rfile.read(int(self.headers["Content-Length"])).decode(), keep_blank_values=True)
            tags = {}
            for key, v in q.items():
                field, sid = key.split("__", 1)
                if v[0].strip():
                    tags.setdefault(sid, {})[field] = v[0].strip()
            os.makedirs(os.path.dirname(TAGS), exist_ok=True)
            with open(TAGS, "w", encoding="utf-8") as f:
                json.dump(tags, f, indent=1)
            self.send_response(303)
            self.send_header("Location", "/")
            self.end_headers()

    print(f"{len(sess)} sessions; open http://localhost:{port}  (Ctrl+C to stop)")
    HTTPServer(("127.0.0.1", port), H).serve_forever()


def report(files, sess, tags):
    cells = collections.defaultdict(lambda: {"seen": [0, 0, 0], "unseen": [0, 0, 0]})  # photos, labelled darts, sessions
    untagged = 0
    for s in sess:
        t = tags.get(s["id"])
        if not t or not t.get("dart_set") or not t.get("angle"):
            untagged += 1
            continue
        c = cells[(t["dart_set"], t["angle"])]["seen" if s["seen"] else "unseen"]
        c[0] += len(s["files"])
        c[1] += stats(files, s)[2]
        c[2] += 1
    print(f"{len(sess)} sessions, {untagged} not tagged yet (dart_set and angle needed)\n")
    print(f"{'dart set':22s}{'angle':22s}{'seen: photos/darts/sess':26s}unseen: photos/darts/sess")
    for (d, a), v in sorted(cells.items()):
        print(f"{d:22s}{a:22s}{'/'.join(map(str, v['seen'])):26s}{'/'.join(map(str, v['unseen']))}")
    seen_sets = {d for (d, a), v in cells.items() if v["seen"][0]}
    seen_angles = {a for (d, a), v in cells.items() if v["seen"][0]}
    unseen = {k: v["unseen"] for k, v in cells.items() if v["unseen"][1] >= 60}
    print("\n2x2 against the shipped model (test cells must be UNSEEN sessions with >= 60 labelled darts):")
    need = []
    for name, cond in (("familiar dart + familiar angle", lambda d, a: d in seen_sets and a in seen_angles),
                       ("unseen dart + familiar angle", lambda d, a: d not in seen_sets and a in seen_angles),
                       ("familiar dart + unseen angle", lambda d, a: d in seen_sets and a not in seen_angles),
                       ("unseen dart + unseen angle", lambda d, a: d not in seen_sets and a not in seen_angles)):
        hit = [(k, v) for k, v in unseen.items() if cond(*k)]
        print(f"  {name:32s} " + (", ".join(f"{k[0]}/{k[1]} ({v[1]} darts)" for k, v in hit) if hit else "MISSING"))
        if not hit:
            need.append(name)
    if need:
        print("\nCollect (>= 100 darts each, 3+ sessions if possible, with the app's training-photo saver, then label corners and tips):")
        for n in need:
            print("  -", n)
    print("\nNote: a dart set is 'unseen' only if NO training session used it; tag the same darts with the same name everywhere.")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--report", action="store_true")
    ap.add_argument("--gap", type=float, default=30, help="minutes of silence that start a new session")
    ap.add_argument("--port", type=int, default=8765)
    a = ap.parse_args()
    files = collect()
    sess = sessions(files, a.gap)
    if a.report:
        report(files, sess, load_tags())
    else:
        serve(files, sess, a.port)


if __name__ == "__main__":
    sys.exit(main())
