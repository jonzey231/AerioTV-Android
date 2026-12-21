#!/usr/bin/env python3
"""Sets up a fresh official Emby server for the contract check: the first-run wizard, one account,
a movie and a show library over the media make_media.sh built, and a full scan. Prints what each
step answered, so a change in Emby's setup calls shows in the job log."""
import argparse, base64, json, sys, time, urllib.error, urllib.parse, urllib.request

AUTH = 'Emby Client="AerioContract", Device="CI", DeviceId="aerio-contract-setup", Version="1"'


def call(url, method="GET", body=None, token=None, quiet=False):
    data = None if body is None else json.dumps(body).encode()
    req = urllib.request.Request(url, data=data, method=method)
    req.add_header("X-Emby-Authorization", AUTH)
    req.add_header("Accept", "application/json")
    if data is not None:
        req.add_header("Content-Type", "application/json")
    if token:
        req.add_header("X-Emby-Token", token)
    try:
        with urllib.request.urlopen(req, timeout=60) as r:
            text = r.read().decode("utf-8", "replace")
            status = r.status
    except urllib.error.HTTPError as e:
        text, status = e.read().decode("utf-8", "replace"), e.code
    except Exception as e:  # not up yet
        text, status = str(e), 0
    if not quiet:
        # Never print a sign-in answer: it holds the token, and CI logs are readable.
        shown = "(sign-in answer not shown)" if "AuthenticateByName" in url else text[:200]
        print(f"{method} {url.split('/emby', 1)[-1]} -> {status} {shown}")
    return status, text


def main():
    p = argparse.ArgumentParser()
    p.add_argument("--url", default="http://localhost:8096")
    p.add_argument("--user", default="contract")
    p.add_argument("--password", default="contract-pass")
    p.add_argument("--media", default="/media")
    p.add_argument("--movies", type=int, default=6)
    p.add_argument("--episodes", type=int, default=4)
    p.add_argument("--avatar", help="a JPEG to give the account a profile picture")
    a = p.parse_args()
    api = a.url.rstrip("/") + "/emby"

    for _ in range(120):
        status, text = call(api + "/System/Info/Public", quiet=True)
        if status == 200:
            print("server up:", text)
            break
        time.sleep(2)
    else:
        sys.exit("Emby did not start")

    call(api + "/Startup/Configuration")
    call(api + "/Startup/Configuration", "POST", {"UICulture": "en-US", "MetadataCountryCode": "US", "PreferredMetadataLanguage": "en"})
    call(api + "/Startup/User")
    call(api + "/Startup/User", "POST", {"Name": a.user, "Password": a.password})
    call(api + "/Startup/Complete", "POST", {})

    token = None
    for _ in range(30):
        status, text = call(api + "/Users/AuthenticateByName", "POST", {"Username": a.user, "Pw": a.password})
        if status == 200:
            token = json.loads(text)["AccessToken"]
            break
        time.sleep(2)
    if not token:
        sys.exit("could not sign in after the wizard")

    if a.avatar:
        s, t = call(api + "/Users/Public", quiet=True)
        uid = json.loads(t)[0]["Id"]
        req = urllib.request.Request(f"{api}/Users/{uid}/Images/Primary", data=base64.b64encode(open(a.avatar, "rb").read()), method="POST")
        req.add_header("X-Emby-Authorization", AUTH)
        req.add_header("X-Emby-Token", token)
        req.add_header("Content-Type", "image/jpeg")
        try:
            with urllib.request.urlopen(req, timeout=60) as r:
                print("profile picture ->", r.status)
        except urllib.error.HTTPError as e:
            print("profile picture ->", e.code, e.read()[:200])

    for name, kind, folder in (("Movies", "movies", "movies"), ("Shows", "tvshows", "shows")):
        path = f"{a.media}/{folder}"
        q = urllib.parse.urlencode({"name": name, "collectionType": kind, "paths": path, "refreshLibrary": "false"})
        body = {"Name": name, "CollectionType": kind, "Paths": [path], "RefreshLibrary": False,
                "LibraryOptions": {"PathInfos": [{"Path": path}], "EnableRealtimeMonitor": False}}
        call(f"{api}/Library/VirtualFolders?{q}", "POST", body, token)
    call(api + "/Library/VirtualFolders", token=token)
    call(api + "/Library/Refresh", "POST", {}, token)

    def count(kind):
        s, t = call(f"{api}/Items?Recursive=true&IncludeItemTypes={kind}&Limit=0", token=token, quiet=True)
        return json.loads(t).get("TotalRecordCount", 0) if s == 200 else -1

    for i in range(150):
        movies, episodes = count("Movie"), count("Episode")
        if i % 10 == 0:
            print(f"scan: {movies} movies, {episodes} episodes")
        if movies >= a.movies and episodes >= a.episodes:
            break
        time.sleep(4)
    else:
        sys.exit(f"scan incomplete: {count('Movie')} movies, {count('Episode')} episodes")
    # Let metadata (ProviderIds from the NFO files) settle after the items appear.
    time.sleep(15)
    s, t = call(f"{api}/Items?Recursive=true&IncludeItemTypes=Movie&Fields=ProviderIds", token=token, quiet=True)
    for item in json.loads(t).get("Items", []):
        print("movie:", item.get("Name"), item.get("ProductionYear"), item.get("ProviderIds"))
    print("Emby ready")


if __name__ == "__main__":
    main()
