#!/usr/bin/env python3
"""
Strict gate for a freshly built filter (build-tools/out/). Exits non-zero —
so the weekly rebuild ships NOTHING — unless every check passes:

  1. file format/size match the header, SHA-256 matches the manifest
  2. every domain in merged-domains.txt is found (no false negatives)
  3. false-positive rate on random names stays near the 1e-6 target
  4. must-never-block domains (banks' infra, connectivity checks, resolvers'
     info pages, VPN providers, common sites) are NOT blocked
  5. known trackers ARE blocked
  6. size sanity vs the filter currently shipped in the app: refuse a list
     that shrank by more than MAX_DROP (a big source silently failed) or
     grew absurdly (a source went haywire)

Run:  python3 build-tools/verify_build.py
"""
import hashlib, json, os, random, string, struct, sys
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

HERE = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.join(HERE, "out")
SHIPPED = os.path.join(os.path.dirname(HERE), "app", "src", "main", "assets", "blocklist-manifest.json")
MAX_DROP = 0.15      # refuse if the new list has >15% fewer domains
MAX_GROWTH = 1.60    # refuse if it's >60% bigger

from must_allow import MUST_ALLOW, FAMILY_MUST_ALLOW   # shared with build_blocklist.py
MUST_BLOCK = [
    "doubleclick.net", "googlesyndication.com", "google-analytics.com",
    "app-measurement.com", "adnxs.com", "scorecardresearch.com",
    "use-application-dns.net", "connect.facebook.net", "udc.yahoo.com",
]

failures = []
def check(name, ok, detail=""):
    print(f"  [{'PASS' if ok else 'FAIL'}] {name}{('  — ' + detail) if detail else ''}")
    if not ok:
        failures.append(name)

gbf_path = os.path.join(OUT, "guardian-default.gbf")
raw = open(gbf_path, "rb").read()
manifest = json.load(open(os.path.join(OUT, "manifest.json")))
check("magic GBF1", raw[:4] == b"GBF1")
k = struct.unpack("<I", raw[4:8])[0]
m = struct.unpack("<Q", raw[8:16])[0]
n = struct.unpack("<Q", raw[16:24])[0]
ba = raw[24:]
check("body size == ceil(m/8)", len(ba) == (m + 7) // 8, f"{len(ba)} vs {(m + 7) // 8}")
check("sha256 matches manifest", hashlib.sha256(raw).hexdigest() == manifest.get("sha256"))
check("k sane (1..64)", 1 <= k <= 64, f"k={k}")

def contains(d):
    h = hashlib.sha256(d.encode()).digest()
    h1 = int.from_bytes(h[0:8], "little"); h2 = int.from_bytes(h[8:16], "little")
    for i in range(k):
        idx = (h1 + i * h2) % m
        if not (ba[idx >> 3] >> (idx & 7)) & 1:
            return False
    return True

def blocked(host):   # same parent walk as the app (BloomFilter.matchesHostOrParent)
    h = host.lower().rstrip(".")
    while "." in h:
        if contains(h):
            return True
        h = h.split(".", 1)[1]
    return False

domains = [l.strip() for l in open(os.path.join(OUT, "merged-domains.txt")) if l.strip()]
check("item count matches header", len(domains) == n, f"{len(domains)} vs {n}")
sample = domains if len(domains) <= 50000 else random.Random(1).sample(domains, 50000)
missing = [d for d in sample if not contains(d)]
check("no false negatives (sample of %d)" % len(sample), not missing, ", ".join(missing[:5]))

# Nov 2026: names removed because a listed parent covers them must all still be blocked.
pruned_path = os.path.join(OUT, "pruned-sample.txt")
if os.path.isfile(pruned_path):
    pruned = [l.strip() for l in open(pruned_path) if l.strip()]
    lost = [d for d in pruned if not blocked(d)]
    check("names covered by a listed parent are still blocked (%d checked)" % len(pruned), not lost, ", ".join(lost[:5]))
    stored = set(domains)
    check("no stored name has a stored parent left", not any(
        any(".".join(d.split(".")[i:]) in stored for i in range(1, d.count("."))) for d in sample[:5000]))

# False-positive sanity. The filter targets 1e-6, i.e. ~1 hit per million
# random names, so this catches a BROKEN build (wrong m/k, bit array mostly
# set: hundreds of hits) without tripping on chance: the old 200k-trial
# "< 2 hits" rule refused a good build on 2 hits (expected 0.2, ~2% odds).
dset = set(domains)
rng = random.Random(7); fp = 0; trials = 1_000_000
for _ in range(trials):
    d = "".join(rng.choices(string.ascii_lowercase, k=14)) + ".com"
    if d not in dset and contains(d):
        fp += 1
check("false-positive rate <= 2e-5 (1M random names)", fp <= 20, f"{fp}/{trials}")

bad_allow = [d for d in MUST_ALLOW if blocked(d)]
check("must-never-block domains pass", not bad_allow, ", ".join(bad_allow))
if bad_allow:
    # Say WHICH source list is responsible, so the fix is obvious.
    try:
        import which_source
        srcs = which_source.load_sources()
        for d in bad_allow:
            print(f"    why {d} is blocked:")
            print("\n".join("    " + l for l in which_source.explain(d, srcs)))
    except Exception as e:
        print(f"    (couldn't trace sources: {e})")
not_blocked = [d for d in MUST_BLOCK if not blocked(d)]
check("known trackers blocked", not not_blocked, ", ".join(not_blocked))

# Dangerous-site filter: same format checks, every entry blocked by the main
# filter, and its own false-positive sanity (a FP here = a wrong "scam" label).
t_raw = open(os.path.join(OUT, "threats.gbf"), "rb").read()
t_k = struct.unpack("<I", t_raw[4:8])[0]; t_m = struct.unpack("<Q", t_raw[8:16])[0]
t_n = struct.unpack("<Q", t_raw[16:24])[0]; t_ba = t_raw[24:]
check("threats.gbf format", t_raw[:4] == b"GBF1" and len(t_ba) == (t_m + 7) // 8 and 1 <= t_k <= 64)
check("threats sha256 matches manifest", hashlib.sha256(t_raw).hexdigest() == manifest.get("threats_sha256"))
t_domains = [l.strip() for l in open(os.path.join(OUT, "threat-domains.txt")) if l.strip()]
check("threats count matches header/manifest", len(t_domains) == t_n == manifest.get("threats_domains"), f"{len(t_domains)} / {t_n}")
check("threats list sane (50k..2M)", 50_000 <= t_n <= 2_000_000, f"{t_n:,}")

def t_contains(d):
    h = hashlib.sha256(d.encode()).digest()
    h1 = int.from_bytes(h[0:8], "little"); h2 = int.from_bytes(h[8:16], "little")
    for i in range(t_k):
        idx = (h1 + i * h2) % t_m
        if not (t_ba[idx >> 3] >> (idx & 7)) & 1:
            return False
    return True
t_sample = t_domains if len(t_domains) <= 20000 else random.Random(3).sample(t_domains, 20000)
check("threats: no false negatives (sample)", all(t_contains(d) for d in t_sample))
t_unblocked = [d for d in t_sample if not blocked(d)]
# v1.14.5: a well-known service is never "a scam site" (build_blocklist.NEVER_THREAT)
_brand = ["disneyplus.com", "www.disneyplus.com", "cdn.bamgrid.com", "netflix.com", "youtube.com", "whatsapp.net",
          "apple.com", "roblox.com", "spotify.com"]
check("threats: never a well-known service", not any(t_contains(d) for d in _brand),
      f"{[d for d in _brand if t_contains(d)]!r}")
check("threats: every entry also blocked by the main filter", not t_unblocked,
      f"{len(t_unblocked)} not blocked, e.g. {t_unblocked[:8]!r}")
t_rng = random.Random(11); t_fp = 0
for _ in range(300_000):
    d = "".join(t_rng.choices(string.ascii_lowercase, k=14)) + ".com"
    if d not in dset and t_contains(d):
        t_fp += 1
check("threats: false-positive rate <= 2e-5 (300k names)", t_fp <= 6, f"{t_fp}/300000")
check("threats: everyday sites not flagged", not any(t_contains(d) for d in MUST_ALLOW))

# v1.14 family filter (optional download): same strictness, its own file.
f_path = os.path.join(OUT, "family.gbf")
f_raw = open(f_path, "rb").read()
f_k = struct.unpack("<I", f_raw[4:8])[0] if len(f_raw) >= 24 else 0      # same header as the main filter
f_m = struct.unpack("<Q", f_raw[8:16])[0] if len(f_raw) >= 24 else 0
f_n = struct.unpack("<Q", f_raw[16:24])[0] if len(f_raw) >= 24 else 0
f_ba = f_raw[24:]
check("family.gbf format", f_raw[:4] == b"GBF1" and len(f_ba) == (f_m + 7) // 8 and 1 <= f_k <= 64)
check("family sha256 matches manifest", hashlib.sha256(f_raw).hexdigest() == manifest.get("family_sha256"))
check("family count matches header/manifest", f_n == manifest.get("family_domains"), f"{f_n} / {manifest.get('family_domains')}")
check("family list sane (500k..12M)", 500_000 <= f_n <= 12_000_000, f"{f_n:,}")
def f_contains(d):
    h = hashlib.sha256(d.encode()).digest()
    h1 = int.from_bytes(h[0:8], "little"); h2 = int.from_bytes(h[8:16], "little")
    for i in range(f_k):
        idx = (h1 + i * h2) % f_m
        if not (f_ba[idx >> 3] >> (idx & 7)) & 1:
            return False
    return True
f_sample = [l.strip() for l in open(os.path.join(OUT, "family-sample.txt")) if l.strip()]
check("family: sample present (>= 1000)", len(f_sample) >= 1000, f"{len(f_sample)}")
check("family: no false negatives (sample)", all(f_contains(d) for d in f_sample))
f_rng = random.Random(17); f_fp = 0
for _ in range(300_000):
    d = "".join(f_rng.choices(string.ascii_lowercase, k=14)) + ".com"
    if f_contains(d):
        f_fp += 1
check("family: false-positive rate <= 4e-5 (300k names)", f_fp <= 12, f"{f_fp}/300000")
def f_blocked(host):
    h = host
    while True:
        if f_contains(h): return True
        if "." not in h: return False
        h = h.split(".", 1)[1]
f_bad = [d for d in FAMILY_MUST_ALLOW if f_blocked(d)]
check("family: everyday and children's sites never flagged", not f_bad, ", ".join(f_bad[:10]))
check("family: an adult-only name is flagged (sanity)", f_blocked("pornhub.com") and f_blocked("xvideos.com"))

stalk_path = os.path.join(OUT, "stalkerware.txt")
stalk = [l.strip() for l in open(stalk_path)] if os.path.isfile(stalk_path) else []
stalk = [d for d in stalk if d]
check("stalkerware list present and sane (300..5000)", 300 <= len(stalk) <= 5000, f"{len(stalk)} domains")
check("stalkerware hash matches manifest",
      hashlib.sha256(("\n".join(sorted(set(stalk))) + "\n").encode()).hexdigest() == manifest.get("stalkerware_sha256"))
check("stalkerware domains are all blocked by the filter", all(blocked(d) for d in stalk[:2000]))

# v1.10 risky web endings (optional strict mode). Optional file: if the
# source failed it's absent and the manifest hash is empty — phones keep theirs.
risky_path = os.path.join(OUT, "risky-tlds.txt")
if os.path.isfile(risky_path):
    import build_blocklist
    risky = [l.strip() for l in open(risky_path) if l.strip()]
    check("risky endings list sane (20..400)", 20 <= len(risky) <= 400, f"{len(risky)}")
    check("risky endings hash matches manifest",
          hashlib.sha256(("\n".join(risky) + "\n").encode()).hexdigest() == manifest.get("risky_tlds_sha256"))
    bad_tlds = [t for t in risky if t in build_blocklist.NEVER_RISKY_TLDS]
    check("risky endings never include everyday ones (.com, .nl, .mk, ...)", not bad_tlds, ", ".join(bad_tlds))
    hit = [d for d in MUST_ALLOW if any(d == t or d.endswith("." + t) for t in risky)]
    check("risky endings don't cover any must-allow site", not hit, ", ".join(hit[:8]))
else:
    check("no risky endings => manifest has no hash", not manifest.get("risky_tlds_sha256"))

if os.path.isfile(SHIPPED):
    shipped = json.load(open(SHIPPED))
    # Compare like with like: what the SOURCES list (before doubles under a parent are removed), so a
    # source that silently failed still shows. A shipped list from before Nov 2026 has only unique_domains.
    old = shipped.get("listed_domains") or shipped.get("unique_domains", 0)
    new = manifest.get("listed_domains") or n
    # A UT1 category taken out of the main list ON PURPOSE (28 Nov 2026: "redirector", ~110,000 proxy/VPN
    # names, moved to the family filter) is not a broken source: compare without it.
    dropped = sorted(set(shipped.get("protection_categories", {})) - set(manifest.get("protection_categories", {})))
    if old and dropped:
        less = sum(int(shipped["protection_categories"][c] or 0) for c in dropped)
        print(f"  (categories left out on purpose: {', '.join(dropped)}; compared without their {less:,} names)")
        old = max(1, old - less)
    if old:
        ratio = new / old
        check(f"size sane vs shipped ({old:,} -> {new:,} listed)", 1 - MAX_DROP <= ratio <= MAX_GROWTH, f"ratio {ratio:.3f}")
    # Every phone checks a new list itself and refuses one with fewer than HALF the entries of the list it
    # has (FilterSanity.mainOk). Never ship a filter that phones would turn down.
    old_stored = shipped.get("unique_domains", 0)
    if old_stored:
        check(f"phones will accept it ({old_stored:,} -> {n:,} stored, must stay above 60%)",
              n >= 0.6 * old_stored, f"ratio {n / old_stored:.3f}")

if failures:
    print(f"\nREFUSED: {len(failures)} check(s) failed — the new filter must not ship.")
    sys.exit(1)
print("\nAll build checks passed — safe to ship.")
