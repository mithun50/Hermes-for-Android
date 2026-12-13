#!/usr/bin/env python3
"""Write manifest-<arch>.json for the layers built by build.sh.

    make_manifest.py <dist-dir> <arch> <base-url> <channel>

<base-url> is where the .tar.zst assets will be downloadable (a GitHub release).
Sign afterwards with:  hfa-sign sign <key> <dist>/manifest-<arch>.json
"""
import hashlib, json, os, sys, time

dist, arch, base_url, channel = sys.argv[1:5]
lock = dict(
    l.split("=", 1) for l in open(os.path.join(os.path.dirname(__file__), "hermes.lock"))
    if "=" in l and not l.startswith("#")
)
hermes_ref = lock["HERMES_REF"].strip().strip('"')


def sha256(p):
    h = hashlib.sha256()
    with open(p, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


layers = []
for name in ("base", "hermes"):
    fname = f"{name}-{arch}.tar.zst"
    path = os.path.join(dist, fname)
    digest = sha256(path)
    layers.append({
        "name": name,
        # Content-addressed version: a layer is only re-downloaded when its bytes change.
        "version": hermes_ref if name == "hermes" else f"{lock['DEBIAN_SUITE'].strip()}-{digest[:8]}",
        "url": f"{base_url.rstrip('/')}/{fname}",
        "sha256": digest,
        "size": os.path.getsize(path),
        "unpacked_size": int(open(os.path.join(dist, f"{name}-{arch}.unpacked")).read().strip()),
    })

manifest = {
    "schema": 1,
    "channel": channel,
    "arch": arch,
    "hermes_version": hermes_ref,
    "created": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
    "layers": layers,
}
out = os.path.join(dist, f"manifest-{arch}.json")
with open(out, "w") as f:
    json.dump(manifest, f, indent=2)
print(out)
