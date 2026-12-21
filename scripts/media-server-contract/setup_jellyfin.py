#!/usr/bin/env python3
"""Sets up a fresh Jellyfin server for the contract check: the first-run wizard, one account, a movie
and a show library over the media make_media.sh built, and a full scan. Prints what each step
answered, so a change in Jellyfin's setup calls shows in the job log."""
import argparse, base64, json, sys, time, urllib.error, urllib.parse, urllib.request

WHO = 'Client="AerioContract", Device="CI", DeviceId="aerio-contract-setup", Version="1"'


def call(url, method="GET", body=None, token=None, quiet=False, data=None, kind="application/json"):
    data = data if body is None else json.dumps(body).encode()
    req = urllib.request.Request(url, data=data, method=method)
    req.add_header("Authorization", "MediaBrowser " + (f'Token="{token}", ' if token else "") + WHO)
    req.add_header("Accept", "application/json")
    if data is not None:
        req.add_header("Content-Type", kind)
    try:
        with urllib.request.urlopen(req, timeout=60) as r:
            text, status = r.read().decode("utf-8", "replace"), r.status
    except urllib.error.HTTPError as e:
        text, status = e.read().decode("utf-8", "replace"), e.code
    except Exception as e:  # not up yet
        text, status = str(e), 0
    if not quiet:
        # Never print a sign-in answer: it holds the token, and CI logs are readable.
        shown = "(sign-in answer not shown)" if "Authenticate" in url else text[:200]
        print(f"{method} {urllib.parse.urlsplit(url).path} -> {status} {shown}")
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
    api = a.url.rstrip("/")

    # The server answers its public address a little before the wizard's calls work.
    for _ in range(120):
        status, text = call(api + "/Startup/User", quiet=True)
        if status == 200:
            break
        time.sleep(2)
    else:
        sys.exit("Jellyfin did not start: " + text[:300])
    call(api + "/System/Info/Public")

    call(api + "/Startup/Configuration", "POST", {"UICulture": "en-US", "MetadataCountryCode": "US", "PreferredMetadataLanguage": "en"})
    call(api + "/Startup/User", "POST", {"Name": a.user, "Password": a.password})
    call(api + "/Startup/RemoteAccess", "POST", {"EnableRemoteAccess": True, "EnableAutomaticPortMapping": False})
    call(api + "/Startup/Complete", "POST")

    token = user = None
    for _ in range(30):
        status, text = call(api + "/Users/AuthenticateByName", "POST", {"Username": a.user, "Pw": a.password})
        if status == 200:
            answer = json.loads(text)
            token, user = answer["AccessToken"], answer["User"]
            break
        time.sleep(2)
    if not token:
        sys.exit("could not sign in after the wizard")

    # A new account is hidden from the sign-in list; show it, as a home server's owner may.
    call(f"{api}/Users/{user['Id']}/Policy", "POST", {**user["Policy"], "IsHidden": False}, token)
    if a.avatar:
        picture = base64.b64encode(open(a.avatar, "rb").read())
        call(f"{api}/UserImage?userId={user['Id']}", "POST", token=token, data=picture, kind="image/jpeg")

    for name, kind, folder in (("Movies", "movies", "movies"), ("Shows", "tvshows", "shows")):
        path = f"{a.media}/{folder}"
        q = urllib.parse.urlencode({"name": name, "collectionType": kind, "paths": path, "refreshLibrary": "false"})
        # No online lookups: the check must not depend on them.
        types = [{"Type": t, "MetadataFetchers": [], "ImageFetchers": []} for t in ("Movie", "Series", "Season", "Episode")]
        options = {"PathInfos": [{"Path": path}], "EnableRealtimeMonitor": False, "TypeOptions": types}
        call(f"{api}/Library/VirtualFolders?{q}", "POST", {"LibraryOptions": options}, token)
    call(api + "/Library/Refresh", "POST", token=token)

    def count(kind):
        s, t = call(f"{api}/Items?recursive=true&includeItemTypes={kind}&limit=0", token=token, quiet=True)
        return json.loads(t).get("TotalRecordCount", 0) if s == 200 else -1

    movies = episodes = 0
    for i in range(150):
        movies, episodes = count("Movie"), count("Episode")
        if i % 10 == 0:
            print(f"scan: {movies} movies, {episodes} episodes")
        if movies >= a.movies and episodes >= a.episodes:
            break
        time.sleep(4)
    else:
        sys.exit(f"scan incomplete: {movies} movies, {episodes} episodes")
    # The items appear before the scan has read their NFO files and joined episodes to their show.
    for tries in range(60):
        s, t = call(api + "/ScheduledTasks", token=token, quiet=True)
        scan = next((x for x in json.loads(t) if x.get("Key") == "RefreshLibrary"), {}) if s == 200 else {}
        s, t = call(f"{api}/Items?recursive=true&includeItemTypes=Series", token=token, quiet=True)
        shows = json.loads(t).get("Items", []) if s == 200 else []
        s, t = call(f"{api}/Shows/{shows[0]['Id']}/Episodes", token=token, quiet=True) if shows else (0, "")
        joined = len(json.loads(t).get("Items", [])) if s == 200 else 0
        if scan.get("State") == "Idle" and joined >= a.episodes:
            break
        if scan.get("State") == "Idle" and tries % 5 == 4:
            # 10.11 joins episodes to a show it met in the same scan only on the next one.
            print(f"{joined} episodes joined to their show; scanning again")
            call(api + "/Library/Refresh", "POST", token=token)
        time.sleep(2)
    else:
        sys.exit(f"the scan did not finish: {scan.get('State')}, {joined} episodes joined to their show")
    s, t = call(f"{api}/Items?recursive=true&includeItemTypes=Movie&fields=ProviderIds", token=token, quiet=True)
    for item in json.loads(t).get("Items", []):
        print("movie:", item.get("Name"), item.get("ProductionYear"), item.get("ProviderIds"))
    print("Jellyfin ready")


if __name__ == "__main__":
    main()
