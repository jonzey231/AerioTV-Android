#!/usr/bin/env python3
"""Compares each fixture with the real server's answer to the same call (saved by the live contract
test under the fixture's name): field names, nesting and JSON types. A real answer has more fields
than a trimmed fixture, so only these are reported as problems:
  - a type that differs (string in one, number in the other, ...)
  - a fixture field the real answer never has (an invented or renamed field)
With --write DIR, each real answer is also written there with its secrets and addresses replaced,
ready to become a fixture (see the media-server-mocks skill)."""
import argparse, json, os, re, sys

KIND = {dict: "object", list: "array", str: "string", bool: "boolean", type(None): "null", int: "number", float: "number"}


def shape(value, path="$", out=None):
    out = {} if out is None else out
    kind = KIND[type(value)]
    out.setdefault(path, set()).add(kind)
    if isinstance(value, dict):
        for k, v in value.items():
            shape(v, f"{path}.{k}", out)
    elif isinstance(value, list):
        for v in value:
            shape(v, f"{path}[]", out)
    return out


SECRET_KEYS = {"AccessToken", "accessToken", "Token", "token", "AccessKey", "ConnectAccessKey", "Password", "Pw", "Secret", "X-Emby-Token", "api_key"}
TOKEN_IN_URL = re.compile(r"(api_key|ApiKey|X-Emby-Token|X-Plex-Token)=[^&\"\s]*")
ADDRESS = re.compile(r"\b(?:127\.0\.0\.1|localhost|172\.\d+\.\d+\.\d+|10\.\d+\.\d+\.\d+|192\.168\.\d+\.\d+)(?::\d+)?")


def redact(value):
    if isinstance(value, dict):
        return {k: ("token-secret" if k in SECRET_KEYS and isinstance(v, str) else redact(v)) for k, v in value.items()}
    if isinstance(value, list):
        return [redact(v) for v in value]
    if isinstance(value, str):
        return TOKEN_IN_URL.sub(r"\1=token-secret", ADDRESS.sub("192.168.1.20:8096", value))
    return value


def main():
    p = argparse.ArgumentParser()
    p.add_argument("--captured", required=True)
    p.add_argument("--fixtures", required=True)
    p.add_argument("--summary")
    p.add_argument("--write")
    a = p.parse_args()
    lines = ["## Fixtures against the real answers", "", "| Fixture | Result | Detail |", "|---|---|---|"]
    problems = 0
    names = sorted(f[:-5] for f in os.listdir(a.fixtures) if f.endswith(".json"))
    for name in names:
        real_path = os.path.join(a.captured, name + ".json")
        if not os.path.exists(real_path):
            lines.append(f"| {name} | not checked | the live test made no such call (Emby Connect needs an account) |")
            continue
        fixture = json.load(open(os.path.join(a.fixtures, name + ".json"), encoding="utf-8"))
        try:
            real = json.load(open(real_path, encoding="utf-8"))
        except ValueError:
            lines.append(f"| {name} | **not JSON** | the real answer is not JSON |")
            problems += 1
            continue
        fs, rs = shape(fixture), shape(real)
        # Under a list the real answer has but left empty, nothing can be checked.
        def unseen(k):
            i = k.find("[]")
            while i != -1:
                if k[:i] in rs and k[:i + 2] not in rs:
                    return True
                i = k.find("[]", i + 2)
            return False
        empty = sorted(k for k in fs if k not in rs and unseen(k))
        missing = sorted(k for k in fs if k not in rs and not unseen(k))
        # An empty list or a null in one of them says nothing about the other's type.
        clash = sorted(
            f"{k}: fixture {'/'.join(sorted(fs[k]))}, real {'/'.join(sorted(rs[k]))}"
            for k in fs if k in rs and not (fs[k] & rs[k]) and "null" not in fs[k] | rs[k]
        )
        extra = len([k for k in rs if k not in fs])
        if missing or clash:
            problems += 1
            detail = "; ".join(clash + [f"never in the real answer: {m}" for m in missing])
            lines.append(f"| {name} | **differs** | {detail[:900]} |")
        else:
            note = f"; not checked, empty in the real answer: {', '.join(empty)}" if empty else ""
            lines.append(f"| {name} | matches | {extra} more fields in the real answer{note} |")
        if a.write:
            os.makedirs(a.write, exist_ok=True)
            with open(os.path.join(a.write, name + ".json"), "w", encoding="utf-8") as f:
                json.dump(redact(real), f, indent=2, ensure_ascii=False)
                f.write("\n")
    text = "\n".join(lines) + "\n"
    print(text)
    if a.summary:
        open(a.summary, "a", encoding="utf-8").write(text)
    print(f"{problems} fixture(s) differ from the real server")
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main())
