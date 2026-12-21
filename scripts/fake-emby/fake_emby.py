#!/usr/bin/env python3
"""A fake Emby server for emulators, devices and screenshots, answering in the real API's shape
(the unit-test fixtures in app/src/test/resources/media-server/emby, which the contract check
holds to a real server).

  python scripts/fake-emby/fake_emby.py                    # the fixture library on port 8096
  python scripts/fake-emby/fake_emby.py --large 20000      # 20,000 movies and 2,000 shows
  python scripts/fake-emby/fake_emby.py --delay-ms 150     # every answer 150 ms late
  python scripts/fake-emby/fake_emby.py --video clip.mp4   # every title plays this file

Sign in with any name and password ("wrong" is refused). Calls after sign-in need the token in
the X-Emby-Token header, as the real server does; a token anywhere in an address is refused and
logged as LEAK, so a test run shows it. Favorites, watched marks and play positions are kept
in memory while it runs. Point the emulator at it with `adb reverse tcp:8096 tcp:8096` and the
address http://127.0.0.1:8096.
"""
import argparse, copy, json, os, re, struct, sys, threading, time, zlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse

HERE = os.path.dirname(os.path.abspath(__file__))
DEFAULT_FIXTURES = os.path.join(HERE, "..", "..", "app", "src", "test", "resources", "media-server", "emby")
TOKEN = "fake-emby-token"
TICKS = 10_000


def load(fixtures, name):
    with open(os.path.join(fixtures, name), encoding="utf-8") as f:
        return json.load(f)


def png(color, w=200, h=300):
    raw = b"".join(b"\x00" + bytes(color) * w for _ in range(h))

    def chunk(t, d):
        c = struct.pack(">I", len(d)) + t + d
        return c + struct.pack(">I", zlib.crc32(t + d) & 0xFFFFFFFF)

    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(raw)) + chunk(b"IEND", b""))


COLORS = [(70, 90, 160), (160, 80, 70), (60, 130, 90), (140, 110, 50), (110, 70, 140)]
POSTERS = [png(c) for c in COLORS]


class Library:
    """Every title the fake serves, by id, plus what this run has done to them."""

    def __init__(self, fixtures, large):
        self.fx = lambda n: load(fixtures, n)
        self.lock = threading.Lock()
        self.favorites, self.played, self.positions = set(), set(), {}
        self.movies, self.shows, self.episodes = [], [], {}
        if large:
            self._large(large)
        else:
            for page in ("movies-page-1.json", "movies-page-2.json"):
                self.movies += self.fx(page)["Items"]
            self.shows = self.fx("series-page.json")["Items"]
            eps = self.fx("episodes.json")["Items"]
            for s in self.shows:
                self.episodes[s["Id"]] = eps
        self.by_id = {i["Id"]: i for i in self.movies + self.shows}
        for eps in self.episodes.values():
            for e in eps:
                self.by_id[e["Id"]] = e
        self.detail = self.fx("item-movie.json")

    def _large(self, n):
        movie = self.fx("movies-page-1.json")["Items"][0]
        show = self.fx("series-page.json")["Items"][0]
        episode = self.fx("episodes.json")["Items"][0]
        for i in range(n):
            m = copy.deepcopy(movie)
            m.update(Id=f"m{i}", Name=f"Movie {i:05d}", SortName=f"movie {i:05d}", ProductionYear=1950 + i % 75)
            m["ProviderIds"] = {"Tmdb": str(100000 + i)}
            m.get("UserData", {}).pop("LastPlayedDate", None)
            self.movies.append(m)
        for i in range(max(1, n // 10)):
            s = copy.deepcopy(show)
            s.update(Id=f"s{i}", Name=f"Show {i:04d}", SortName=f"show {i:04d}")
            s["ProviderIds"] = {"Tmdb": str(300000 + i)}
            self.shows.append(s)
            eps = []
            for season in (1, 2):
                for ep in range(1, 11):
                    e = copy.deepcopy(episode)
                    e.update(Id=f"s{i}e{season}x{ep}", Name=f"Episode {ep}", SeriesId=s["Id"], SeriesName=s["Name"],
                             ParentIndexNumber=season, IndexNumber=ep)
                    eps.append(e)
            self.episodes[s["Id"]] = eps

    def with_state(self, item):
        item = copy.deepcopy(item)
        ud = item.setdefault("UserData", {})
        with self.lock:
            ud["IsFavorite"] = item["Id"] in self.favorites
            ud["Played"] = item["Id"] in self.played
            ticks = self.positions.get(item["Id"])
            if ticks is not None:
                ud["PlaybackPositionTicks"] = ticks
                ud["LastPlayedDate"] = time.strftime("%Y-%m-%dT%H:%M:%S.0000000Z", time.gmtime())
        return item


def main():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--port", type=int, default=8096)
    p.add_argument("--host", default="127.0.0.1")
    p.add_argument("--fixtures", default=DEFAULT_FIXTURES)
    p.add_argument("--large", type=int, default=0, help="serve this many generated movies (and a tenth as many shows)")
    p.add_argument("--delay-ms", type=int, default=0)
    p.add_argument("--video", help="a video file every title plays (without it, playing answers 404)")
    a = p.parse_args()
    lib = Library(a.fixtures, a.large)
    video = open(a.video, "rb").read() if a.video else None

    class H(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"

        def log_message(self, *args):
            sys.stdout.write("%s %s\n" % (self.command, self.path))
            sys.stdout.flush()

        def send(self, code, body=b"", ctype="application/json"):
            if not isinstance(body, (bytes, bytearray)):
                body = (body if isinstance(body, str) else json.dumps(body)).encode()
            self.send_response(code)
            self.send_header("Content-Type", ctype)
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

        def send_video(self):
            """The file, whole or the byte range the player asked for."""
            first, last, code = 0, len(video) - 1, 200
            wanted = re.match(r"bytes=(\d*)-(\d*)$", self.headers.get("Range") or "")
            if wanted and wanted.group(1):
                first, code = min(int(wanted.group(1)), last), 206
                last = min(int(wanted.group(2) or last), last)
            self.send_response(code)
            self.send_header("Content-Type", "video/mp4")
            self.send_header("Accept-Ranges", "bytes")
            if code == 206:
                self.send_header("Content-Range", f"bytes {first}-{last}/{len(video)}")
            self.send_header("Content-Length", str(last - first + 1))
            self.end_headers()
            try:
                self.wfile.write(video[first:last + 1])
            except ConnectionError:
                pass  # the player stopped reading, which is how seeking works

        def body(self):
            n = int(self.headers.get("Content-Length") or 0)
            raw = self.rfile.read(n) if n else b""
            try:
                return json.loads(raw or b"{}")
            except ValueError:
                return {}

        def page(self, items, q):
            start = int(q.get("StartIndex", ["0"])[0])
            limit = int(q.get("Limit", [str(len(items))])[0])
            return {"Items": [lib.with_state(i) for i in items[start:start + limit]], "TotalRecordCount": len(items), "StartIndex": start}

        def route(self):
            if a.delay_ms:
                time.sleep(a.delay_ms / 1000)
            u = urlparse(self.path)
            path, q, m = u.path, parse_qs(u.query), self.command
            if path.startswith("/emby"):
                path = path[5:]
            if TOKEN in self.path or "api_key" in q:
                sys.stdout.write("LEAK token in an address: %s\n" % self.path)
                return self.send(400, {"error": "token in address"})
            # Before sign-in.
            if path == "/System/Info/Public":
                return self.send(200, lib.fx("system-info-public.json"))
            if path == "/Users/Public":
                return self.send(200, lib.fx("users-public.json"))
            if path == "/Users/AuthenticateByName" and m == "POST":
                if self.body().get("Pw") == "wrong":
                    return self.send(401, "Invalid username or password entered.", "text/plain")
                auth = lib.fx("authenticate.json")
                auth["AccessToken"] = TOKEN
                return self.send(200, auth)
            if "/Images/" in path:
                return self.send(200, POSTERS[sum(map(ord, path)) % len(POSTERS)], "image/png")
            if self.headers.get("X-Emby-Token") != TOKEN:
                return self.send(401, "Access token is invalid or expired.", "text/plain")

            parts = path.strip("/").split("/")
            if path.endswith("/Views"):
                return self.send(200, lib.fx("views.json"))
            if path.endswith("/Items/Resume"):
                started = [i for i in lib.by_id.values() if i.get("Type") == "Episode" and lib.positions.get(i["Id"])]
                return self.send(200, self.page(started, q) if (a.large or started) else lib.fx("resume.json"))
            if path == "/Shows/NextUp":
                return self.send(200, lib.fx("nextup.json") if not a.large else self.page([], q))
            if path.endswith("/Items/Latest"):
                if "Episode" in q.get("IncludeItemTypes", [""])[0]:
                    eps = [e for s in lib.shows[:20] for e in lib.episodes[s["Id"]][:1]]
                    return self.send(200, [lib.with_state(e) for e in eps] if a.large else lib.fx("latest-episodes.json"))
                return self.send(200, [lib.with_state(i) for i in lib.movies[:40]] if a.large else lib.fx("latest-movies.json"))
            if len(parts) == 4 and parts[0] == "Users" and parts[2] == "FavoriteItems":
                with lib.lock:
                    (lib.favorites.add if m == "POST" else lib.favorites.discard)(parts[3])
                return self.send(200, {"IsFavorite": m == "POST", "Played": parts[3] in lib.played, "PlaybackPositionTicks": 0, "PlayCount": 0})
            if len(parts) == 4 and parts[0] == "Users" and parts[2] == "PlayedItems":
                with lib.lock:
                    (lib.played.add if m == "POST" else lib.played.discard)(parts[3])
                    lib.positions.pop(parts[3], None)
                return self.send(200, {"Played": m == "POST", "PlaybackPositionTicks": 0, "PlayCount": 1 if m == "POST" else 0})
            if path.endswith("/Items") and parts[0] == "Users":
                if q.get("Filters", [""])[0] == "IsFavorite":
                    return self.send(200, self.page([i for i in lib.by_id.values() if i["Id"] in lib.favorites], q))
                parent = q.get("ParentId", [""])[0]
                return self.send(200, self.page(lib.shows if parent == "lib-shows" else lib.movies, q))
            if len(parts) == 4 and parts[0] == "Users" and parts[2] == "Items":
                item = lib.by_id.get(parts[3])
                if item is None:
                    return self.send(404, "Item not found", "text/plain")
                detail = copy.deepcopy(lib.detail)
                detail.update({k: v for k, v in item.items() if k not in ("MediaSources",)})
                return self.send(200, lib.with_state(detail))
            if len(parts) == 2 and parts[0] == "Users":
                return self.send(200, lib.fx("user.json"))
            if parts[0] == "Shows" and parts[-1] == "Episodes":
                return self.send(200, self.page(lib.episodes.get(parts[1], []), q))
            if path.startswith("/Sessions/Playing"):
                b = self.body()
                if b.get("ItemId") and "PositionTicks" in b:
                    with lib.lock:
                        lib.positions[b["ItemId"]] = int(b["PositionTicks"])
                return self.send(204)
            if path.startswith("/Videos/ActiveEncodings"):
                return self.send(204)
            if video and path.startswith("/Videos/") and path.endswith("/stream"):
                return self.send_video()
            sys.stdout.write("MISS %s %s\n" % (m, self.path))
            return self.send(404, "{}")

        do_GET = do_POST = do_DELETE = route

    print(f"fake Emby on http://{a.host}:{a.port} ({len(lib.movies)} movies, {len(lib.shows)} shows)", flush=True)
    ThreadingHTTPServer((a.host, a.port), H).serve_forever()


if __name__ == "__main__":
    main()
