#!/usr/bin/env python3
"""Build SkyWatch's offline type pictures from Wikipedia / Wikimedia Commons (Python 3.8+, no packages).

Run on a computer with internet access:   python tools/fetch_type_photos.py
It saves pictures and credits into app/src/main/assets/photos, writes photo-review.html beside the
plugin folder so you can check every match, and zips the plugin folder for the TAK.gov pipeline.
Fix wrong pictures in tools/photo-overrides.txt (CODE|File:Name on Commons.jpg, CODE|File:Name.jpg|accept to keep a picture whose license
you checked yourself, or CODE|skip),
then run it again. Only public domain, free-use, CC0, CC BY, CC BY-SA and Open Government Licence files are kept.
"""
import argparse, html, json, os, re, sys, time, urllib.parse, urllib.request, zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ASSETS = os.path.join(ROOT, "app", "src", "main", "assets")
OUT = os.path.join(ASSETS, "photos")
WIKI = "https://en.wikipedia.org/w/api.php"
COMMONS = "https://commons.wikimedia.org/w/api.php"
AGENT = "SkyWatch-photo-builder/1.11"


def get(url):
    for attempt in range(4):
        try:
            with urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": AGENT}), timeout=30) as r:
                return r.read()
        except urllib.error.HTTPError as e:
            if e.code not in (429, 503) or attempt == 3:
                raise
            time.sleep(int(e.headers.get("Retry-After") or 0) or 15 * (attempt + 1))


def api(base, **q):
    q.update(action="query", format="json", formatversion="2")
    return json.loads(get(base + "?" + urllib.parse.urlencode(q))).get("query", {})


def find_file(name):
    """The lead picture of the best matching Wikipedia article."""
    pages = api(WIKI, generator="search", gsrsearch=name + " aircraft", gsrlimit="1",
                prop="pageimages", piprop="name").get("pages", [])
    return "File:" + pages[0]["pageimage"] if pages and pages[0].get("pageimage") else None


def allowed(lic):
    l = lic.lower()
    words = re.split(r"[^a-z]+", l)
    if "nc" in words or "nd" in words:
        return False
    return (l.startswith(("public domain", "pd", "cc0", "cc by", "cc-by", "copyrighted free use"))
            or "ogl" in words or "open government licence" in l or "open government license" in l)


def plain(s):
    return " ".join(html.unescape(re.sub(r"<[^>]+>", " ", s or "")).split())


def info(title):
    pages = api(COMMONS, titles=title, prop="imageinfo", iiprop="url|extmetadata|mime",
                iiurlwidth="640").get("pages", [])
    if not pages or not pages[0].get("imageinfo"):
        return None
    i = pages[0]["imageinfo"][0]
    m = i.get("extmetadata", {})
    val = lambda k: plain(m.get(k, {}).get("value", ""))
    return {"url": i.get("thumburl"), "page": i.get("descriptionurl", ""), "license": val("LicenseShortName"),
            "author": (val("Attribution") or val("Artist"))[:160] or "see source page"}


def types():
    with open(os.path.join(ASSETS, "types.psv"), encoding="utf-8") as f:
        for line in f:
            p = line.rstrip("\n").split("|")
            if len(p) >= 10 and not line.startswith("#"):
                yield p[0].strip().upper(), p[2].strip()


def overrides():
    path = os.path.join(ROOT, "tools", "photo-overrides.txt")
    out = {}
    if os.path.exists(path):
        with open(path, encoding="utf-8-sig") as f:
            for line in f:
                if "|" in line and not line.startswith("#"):
                    k, v = line.split("|", 1)
                    out[k.strip().upper()] = v.strip()
    return out


def make_zip():
    with open(os.path.join(ROOT, "app", "build.gradle"), encoding="utf-8") as f:
        text = f.read()
    ver = re.search(r'ext\.PLUGIN_VERSION = "([^"]+)"', text).group(1)
    atak = re.search(r'ext\.ATAK_VERSION = "([^"]+)"', text).group(1)
    parent, top = os.path.split(ROOT)
    path = os.path.join(parent, "SkyWatch-%s-atak%s-photos-pipeline-source.zip" % (ver, atak))
    with zipfile.ZipFile(path, "w", zipfile.ZIP_DEFLATED) as z:
        for d, dirs, files in os.walk(ROOT):
            dirs[:] = [x for x in dirs if x not in ("build", ".gradle", "__pycache__")]
            for n in files:
                if not n.endswith(".class"):
                    full = os.path.join(d, n)
                    z.write(full, top + "/" + os.path.relpath(full, ROOT).replace(os.sep, "/"))
    return path


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--only", help="comma separated type codes")
    ap.add_argument("--delay", type=float, default=1.5, help="seconds between types")
    a = ap.parse_args()
    os.makedirs(OUT, exist_ok=True)
    credits_path = os.path.join(OUT, "credits.tsv")
    done = {}
    if os.path.exists(credits_path):
        with open(credits_path, encoding="utf-8") as f:
            done = {l.split("\t")[0]: l.rstrip("\n").split("\t") for l in f if l.strip()}
    over, missing = overrides(), []
    only = set(a.only.upper().split(",")) if a.only else None
    for code, name in types():
        if only and code not in only:
            continue
        want = over.get(code)
        accept = False  # "CODE|File:Name.jpg|accept" keeps a picture whose license you checked yourself
        if want and want.endswith("|accept"):
            want, accept = want[:-7].strip(), True
        pic = os.path.join(OUT, code + ".jpg")
        if want == "skip":
            done.pop(code, None)
            if os.path.exists(pic):
                os.remove(pic)
            continue
        if code in done and os.path.exists(pic) and (not want or done[code][4] == want):
            continue
        try:
            title = want or find_file(name)
            i = info(title) if title else None
            if not i or not i["url"] or not (accept or allowed(i["license"])):
                raise ValueError("no openly licensed picture found" if not i else "license: " + i["license"])
            data = get(i["url"])
            if not data.startswith(b"\xff\xd8"):
                raise ValueError("not a photograph: " + title)
            with open(pic, "wb") as f:
                f.write(data)
            done[code] = [code, i["author"], i["license"], i["page"], title]
            print("ok   ", code, title)
        except Exception as e:  # one bad type must not stop the run
            missing.append(code)
            print("MISS ", code, name, "-", e)
        with open(credits_path, "w", encoding="utf-8") as f:
            f.writelines("\t".join(done[k]) + "\n" for k in sorted(done))
        time.sleep(a.delay)
    with open(credits_path, "w", encoding="utf-8") as f:
        f.writelines("\t".join(done[k]) + "\n" for k in sorted(done))
    review = os.path.join(os.path.dirname(ROOT), "photo-review.html")
    base = urllib.parse.quote(os.path.basename(ROOT) + "/app/src/main/assets/photos/")
    names = dict(types())
    with open(review, "w", encoding="utf-8") as f:
        f.write('<meta charset="utf-8"><h1>Check each picture matches its type</h1>')
        for k in sorted(done):
            f.write('<figure style="display:inline-block;width:320px;vertical-align:top">'
                    '<img src="%s%s.jpg" width="320"><figcaption><b>%s</b> %s<br>%s, %s</figcaption></figure>'
                    % (base, k, k, html.escape(names.get(k, "")), html.escape(done[k][1]), html.escape(done[k][2])))
    print("\n%d pictures. Missing this run: %s" % (len(done), ", ".join(missing) or "none"))
    print("Review:", review)
    if done:
        print("Pipeline zip:", make_zip())
    else:
        sys.exit("No pictures were downloaded; check the internet connection.")


if __name__ == "__main__":
    main()
