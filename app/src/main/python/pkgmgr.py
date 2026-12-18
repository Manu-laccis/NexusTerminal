"""pkg: installa pacchetti Python puri (senza parti native) da PyPI nella cartella dell'app."""
import io
import json
import os
import re
import shutil
import sys
import urllib.request
import zipfile
import hashlib

MAX_BYTES = 50 * 1024 * 1024
# Spazio massimo occupato in totale dai pacchetti installati.
LIMIT_BYTES = 2 * 1024 * 1024 * 1024
_state = {"lib": None}
USAGE = (
    "uso: pkg install nome...   installa da PyPI (solo pacchetti Python puri)\n"
    "     pkg remove nome...    rimuove\n"
    "     pkg list              elenco installati e spazio usato\n"
    "     pkg status            spazio usato (massimo 2 GB)\n"
)


def setup(libdir):
    os.makedirs(os.path.join(libdir, ".pkg"), exist_ok=True)
    _state["lib"] = libdir
    if libdir not in sys.path:
        sys.path.append(libdir)


def _fmt(n):
    if n >= 1024 * 1024 * 1024:
        return "%.2f GB" % (n / (1024.0 ** 3))
    if n >= 1024 * 1024:
        return "%.1f MB" % (n / (1024.0 * 1024))
    return "%d KB" % (n // 1024)


def usage(lib=None):
    """Byte occupati dai pacchetti installati (tutta la cartella dei pacchetti)."""
    root = lib or _state["lib"]
    total = 0
    for base, _dirs, files in os.walk(root):
        for f in files:
            try:
                total += os.path.getsize(os.path.join(base, f))
            except OSError:
                pass
    return total


def _norm(n):
    return re.sub(r"[-_.]+", "-", n).lower()


def _rec(name):
    return os.path.join(_state["lib"], ".pkg", _norm(name) + ".json")


def _installed(name):
    if os.path.exists(_rec(name)):
        return True
    try:
        import importlib.metadata as md
        md.version(name)
        return True
    except Exception:
        return False


def _get(url):
    req = urllib.request.Request(url, headers={"User-Agent": "NexusTerminal"})
    with urllib.request.urlopen(req, timeout=30) as r:
        data = r.read(MAX_BYTES + 1)
    if len(data) > MAX_BYTES:
        raise IOError("file troppo grande")
    return data


def _pick_wheel(urls):
    for u in urls:
        fn = u.get("filename", "")
        if u.get("packagetype") == "bdist_wheel" and fn.endswith("-none-any.whl"):
            return u
    return None


def _deps(info):
    out = []
    for r in info.get("requires_dist") or []:
        if "extra ==" in r or "extra==" in r:
            continue
        m = re.match(r"\s*([A-Za-z0-9._-]+)", r)
        if m:
            out.append(m.group(1))
    return out


def _extract(zf, lib):
    names = []
    # Si controlla lo spazio sul contenuto vero (non solo sulla dimensione scaricata).
    need = sum(i.file_size for i in zf.infolist())
    if usage(lib) + need > LIMIT_BYTES:
        raise IOError("spazio finito: pacchetti %s su %s massimi" % (_fmt(usage(lib)), _fmt(LIMIT_BYTES)))
    root = os.path.realpath(lib)
    for n in zf.namelist():
        dest = os.path.realpath(os.path.join(lib, n))
        if not dest.startswith(root + os.sep):
            raise IOError("percorso non sicuro nel pacchetto")
    zf.extractall(lib)
    for n in zf.namelist():
        top = n.split("/")[0]
        if top and top not in names:
            names.append(top)
    return names


def install(name, out, seen):
    key = _norm(name)
    if key in seen:
        return True
    seen.add(key)
    if _installed(name):
        out.write("%s: già presente\n" % name)
        return True
    try:
        meta = json.loads(_get("https://pypi.org/pypi/%s/json" % name))
    except Exception as e:
        out.write("pkg: %s non trovato o rete assente (%s)\n" % (name, e))
        return False
    wheel = _pick_wheel(meta.get("urls", []))
    if wheel is None:
        out.write("pkg: %s ha parti native e qui non si può installare\n" % name)
        return False
    size = wheel.get("size") or 0
    if usage() + size > LIMIT_BYTES:
        out.write("pkg: spazio finito (%s su %s). Rimuovi qualcosa con pkg remove.\n" % (_fmt(usage()), _fmt(LIMIT_BYTES)))
        return False
    out.write("scarico %s %s...\n" % (name, meta["info"]["version"]))
    try:
        data = _get(wheel["url"])
        want = (wheel.get("digests") or {}).get("sha256")
        if want and hashlib.sha256(data).hexdigest() != want:
            raise IOError("il file scaricato non corrisponde al controllo di PyPI")
        zf = zipfile.ZipFile(io.BytesIO(data))
        names = _extract(zf, _state["lib"])
    except Exception as e:
        out.write("pkg: installazione di %s fallita (%s)\n" % (name, e))
        return False
    with open(_rec(name), "w") as f:
        json.dump({"version": meta["info"]["version"], "files": names}, f)
    out.write("installato: %s\n" % name)
    ok = True
    for d in _deps(meta["info"]):
        ok = install(d, out, seen) and ok
    return ok


def remove(name, out):
    p = _rec(name)
    if not os.path.exists(p):
        out.write("pkg: %s non è installato da pkg\n" % name)
        return False
    with open(p) as f:
        files = json.load(f)["files"]
    for n in files:
        t = os.path.join(_state["lib"], n)
        if os.path.isdir(t):
            shutil.rmtree(t, ignore_errors=True)
        elif os.path.exists(t):
            os.remove(t)
    os.remove(p)
    out.write("rimosso: %s\n" % name)
    return True


def run(argv_joined, libdir, sink):
    setup(libdir)
    args = [a for a in (argv_joined or "").split("\x1f") if a]
    out = sink
    if not args or args[0] in ("-h", "--help", "help"):
        out.write(USAGE)
        return 0 if args else 2
    cmd, names = args[0], args[1:]
    if cmd in ("install", "add", "i"):
        if not names:
            out.write(USAGE)
            return 2
        seen = set()
        ok = True
        for n in names:
            ok = install(n, out, seen) and ok
        return 0 if ok else 1
    if cmd in ("remove", "uninstall", "rm"):
        ok = True
        for n in names:
            ok = remove(n, out) and ok
        return 0 if ok else 1
    if cmd in ("list", "ls"):
        d = os.path.join(libdir, ".pkg")
        for f in sorted(os.listdir(d)):
            with open(os.path.join(d, f)) as fh:
                out.write("%s %s\n" % (f[:-5], json.load(fh)["version"]))
        out.write("spazio: %s su %s\n" % (_fmt(usage()), _fmt(LIMIT_BYTES)))
        return 0
    if cmd in ("status", "du"):
        out.write("pacchetti: %s su %s massimi\n" % (_fmt(usage()), _fmt(LIMIT_BYTES)))
        return 0
    out.write("pkg: comando sconosciuto: %s\n%s" % (cmd, USAGE))
    return 2
