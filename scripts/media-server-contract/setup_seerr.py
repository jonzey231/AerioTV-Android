#!/usr/bin/env python3
"""Sets up a fresh Jellyseerr (or Seerr) for the contract check, signed in to and pointed at the
contract Emby or Jellyfin server, as a person would in its first-run screens. The app's own sign-in is then
checked by SeerrLiveContractTest. Prints what each step answered."""
import argparse, http.cookiejar, json, sys, time, urllib.error, urllib.request


def main():
    p = argparse.ArgumentParser()
    p.add_argument("--url", default="http://localhost:5055")
    p.add_argument("--kind", choices=["emby", "jellyfin"], default="emby")
    p.add_argument("--host", help="the media server's name on the shared network; its kind when not given")
    p.add_argument("--port", type=int, default=8096)
    p.add_argument("--user", default="contract")
    p.add_argument("--password", default="contract-pass")
    a = p.parse_args()
    api = a.url.rstrip("/") + "/api/v1"
    jar = http.cookiejar.CookieJar()
    opener = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(jar))

    def call(path, method="GET", body=None):
        data = None if body is None else json.dumps(body).encode()
        req = urllib.request.Request(api + path, data=data, method=method)
        req.add_header("Accept", "application/json")
        if data is not None:
            req.add_header("Content-Type", "application/json")
        try:
            with opener.open(req, timeout=60) as r:
                text, status = r.read().decode("utf-8", "replace"), r.status
        except urllib.error.HTTPError as e:
            text, status = e.read().decode("utf-8", "replace"), e.code
        except Exception as e:
            text, status = str(e), 0
        print(f"{method} {path} -> {status} {text[:300]}")
        return status, text

    for _ in range(90):
        status, _ = call("/status")
        if status == 200:
            break
        time.sleep(2)
    else:
        sys.exit("request server did not start")

    call("/settings/public")
    signed = False
    for _ in range(10):
        status, _ = call("/auth/jellyfin", "POST", {
            "username": a.user, "password": a.password, "hostname": a.host or a.kind, "port": a.port,
            "useSsl": False, "urlBase": "", "email": "contract@example.test", "serverType": 3 if a.kind == "emby" else 2,
        })
        if status == 200:
            signed = True
            break
        time.sleep(5)
    if not signed:
        sys.exit("first sign-in with " + a.kind + " failed")
    call("/settings/jellyfin/library?sync=true")
    call("/settings/initialize", "POST", {})
    status, text = call("/settings/public")
    print("request server ready:", text[:500])


if __name__ == "__main__":
    main()
