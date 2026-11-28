#!/usr/bin/env python3
"""
Guardian blocklist build tool  (Phase 1, steps 2-5)

Turns the raw UT1 category lists (plus StevenBlack / EasyList / EasyPrivacy
when present) into ONE compact Bloom filter the phone can query instantly.

Design rules this follows:
  - No double work: every source is read once, merged once, compiled once.
  - Keep ALL categories on disk (already extracted); only the PROTECTION set
    is compiled into the default filter. Content categories (adult, gambling,
    social, ...) stay available for an optional, off-by-default toggle later.
  - The phone never parses raw text: it ships the compiled .gbf filter only.

Output (written to  build-tools/out/ ):
  guardian-default.gbf   <- the Bloom filter (default protection set)
  manifest.json          <- what went in, counts, parameters
  build-report.txt       <- human-readable summary
  merged-domains.txt      <- the deduped domain list (for auditing/testing)

Run:  python3 build_blocklist.py
No third-party packages required (standard library only).
"""

import os, sys, json, math, struct, hashlib, time, tarfile
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from must_allow import MUST_ALLOW, FAMILY_MUST_ALLOW   # shared with verify_build.py

# --- paths -------------------------------------------------------------------
HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)                      # the privacy/ project root
UT1  = os.path.join(ROOT, "blocklists", "ut1", "blacklists")
OUT  = os.path.join(HERE, "out")

# --- which UT1 categories are PROTECTION (on by default) ---------------------
# NOTE: UT1's ad list is called "publicite", not "ads".
# These are safety/tracking categories that do NOT break normal phone use.
PROTECTION_CATEGORIES = [
    "publicite",           # ads / ad networks
    "malware",             # known bad / malware domains
    "phishing",            # phishing pages
    "cryptojacking",       # in-browser crypto miners
    "stalkerware",         # covert monitoring apps calling home
    "marketingware",       # aggressive marketing / tracking
    "ddos",                # hosts used in DDoS
    "hacking",             # attack / exploit infrastructure
    "dialer",              # premium-rate dialer scams
    "doh",                 # DNS-over-HTTPS servers apps use to bypass filtering
    "dynamic-dns",         # dynamic-DNS hosts commonly used as malware C2
    "residential-proxies", # proxy/abuse infrastructure
    # "redirector" moved to the family filter (28 Nov 2026): despite its name it is
    # UT1's list of proxies, anonymisers and VPN services - ways AROUND a filter -
    # not click tracking. In the main list it blocked Tailscale, NordVPN, ExpressVPN,
    # the Tor Project and company VPNs (Zscaler, Check Point) for everyone.
]

# EXTRA protective-ish, but higher false-positive risk. NOT on by default.
# Move any of these up into PROTECTION_CATEGORIES if the on-device test shows
# they help more than they hurt.
EXTRA_OPTIONAL = [
    "shortener",           # url shorteners (blocks bit.ly-style links)
    "warez",               # piracy sites (often malware-laden, but also content)
    "fakenews",            # editorial judgment, not a security threat
    "dangerous_material",  # content filtering, not safety
]

# CONTENT filtering: kept on disk, NOT compiled into the default filter.
# Optional, hidden, off-by-default toggle in a later phase (parental-style).
# Blocking these by default would break normal use.
CONTENT_CATEGORIES = [
    "adult", "porn", "mixed_adult", "lingerie", "gambling", "arjel",
    "social_networks", "games", "shopping", "dating", "sports", "press",
    "blog", "radio", "audio-video", "manga", "celebrity", "cooking", "chat",
    "forums", "webmail", "mail", "filehosting", "download", "jobsearch",
    "sect", "astrology", "drugs", "drogue", "violence", "agressif",
    "aggressive", "mobile-phone", "translation", "cleaning", "remote-control",
    "vpn", "proxy", "bitcoin", "sexual_education",
]

# v1.14 FAMILY FILTER (optional, off by default in the app): the adult, gambling and
# dating categories, minus the allowlist below, as a SECOND filter the phone downloads
# only when a parent switches it on. sexual_education is left out on purpose.
FAMILY_CATEGORIES = ["adult", "porn", "mixed_adult", "lingerie", "gambling", "arjel", "dating",
                     "redirector"]   # proxies / anonymisers / VPN services: ways around the family filter
FAMILY_FALSE_POSITIVE_RATE = 1e-5   # a bigger list; 1e-5 keeps it near 10 MB

# NEVER BLOCK. These are whitelists, real banking sites, or sites for children /
# education. Blocking any of them would be a bug. Listed so it is explicit.
NEVER_BLOCK = [
    "liste_blanche", "liste_bu", "exceptions_liste_bu",   # whitelists
    "bank", "financial",                                   # real banking sites
    "child", "educational_games",                          # sites for kids
    "special", "reaffected", "update", "ai",               # infra / benign
    "associations_religieuses",
]

# Hard allowlist applied to the FINAL merged set (all sources, not just UT1).
# These UT1 category domain-lists are subtracted after the merge, so no external
# list (EasyList / EasyPrivacy / OISD / StevenBlack) can ever sinkhole a real
# bank or a whitelisted site — even if that list contains a bad domain-level rule.
ALLOWLIST_CATEGORIES = [
    "liste_blanche",           # UT1 general whitelist
    "bank", "financial",       # real banking / finance sites
    # NOTE: 'liste_bu' is deliberately EXCLUDED — it is an institutional whitelist
    # that contains ad/tracker hosts (e.g. doubleclick.net), so using it as an
    # allowlist would un-block real trackers. bank+financial+liste_blanche cover
    # the real banking/whitelist domains we care about.
]

# Individual infrastructure domains we NEVER block — sinkholing these would be a
# false-positive that breaks legitimate service. Public DNS resolvers (and their
# help/diagnostic pages) live here: some blocklists include e.g. one.one.one.one,
# which would block Guardian's own upstream resolver's domain. Both Cloudflare and
# Quad9 are listed so we can switch the upstream resolver freely later.
ALLOWLIST_DOMAINS = [
    # Quad9's info site (NOT its DoH endpoint). The DoH endpoints that used to
    # be allowlisted here (one.one.one.one, cloudflare-dns.com, dns.quad9.net,
    # dns.google) were REMOVED on purpose: browsers use them to bypass the
    # filter via "secure DNS". They are now blocked by the hagezi_doh source so
    # every browser falls back to normal DNS, which we filter. Users who really
    # want one can un-block it with the in-app allowlist.
    "quad9.net",
    # Shared services whose pages differ only by PATH (sites.google.com/view/…):
    # DNS can't tell one page from another, so a list naming the host would
    # block every page on it. MetaMask's list named sites.google.com (Nov 2026)
    # and verify_build.py rightly refused the build.
    "sites.google.com", "docs.google.com", "drive.google.com",
    # Network connectivity / captive-portal checks — blocking these makes the OS
    # think there's "no internet" even when there is. Defensive: never sinkhole.
    "connectivitycheck.gstatic.com",
    "connectivitycheck.android.com",
    "clients3.google.com",
    "captive.apple.com",
    # Legitimate VPN providers — a privacy app must not block privacy tools (and
    # Guardian's own tunnel uses these). ONLY the official domains; lookalike/scam
    # variants (mullvad-download.*, etc.) deliberately stay blocked.
    "mullvad.net",
    "protonvpn.com",
    "proton.me",
    "ivpn.net",
    # Browser ad-block list updates — a blocker must never starve OTHER blockers
    # of their filter lists (learned the hard way: Brave stuck without its lists
    # scores ~18 points worse on ad-block tests). Update endpoints only; Brave's
    # telemetry domains (p3a.brave.com etc.) deliberately stay blocked.
    "componentupdater.brave.com",
    "go-updater.brave.com",
    "brave-core-ext.s3.brave.com",
]

# DANGEROUS-SITE set (v1.8): a second, smaller Bloom filter of the phishing /
# scam / malware part of the list. Every domain in it is ALSO in the main
# filter (so it's blocked either way); the app uses this one only to tell the
# user WHY — "that link is a known scam site" — instead of a silent failure.
THREAT_CATEGORIES = ["phishing", "malware", "cryptojacking", "ddos", "hacking", "dialer"]
THREAT_EXTRA_SOURCES = ["phishing_army", "dandelion_am", "nocoin", "hagezi_tif", "urlhaus", "threatfox", "metamask"]

# v1.14.5: a well-known service's own domains are never "a scam site". A child's tablet reported Disney+
# reaching "a known scam or malware server" (20 Oct 2026): one of its servers sat on a threat list. These stay
# wherever the main filter puts them (an ad or tracker subdomain is still blocked); they only never get the
# scary label. Brand-owned hosts only — never domains that host other people's content (amazonaws, cloudfront,
# github.io, …), where a scam subdomain is a real scam.
NEVER_THREAT = [
    "disneyplus.com", "disney-plus.net", "bamgrid.com", "dssott.com", "go.com",
    "netflix.com", "nflxvideo.net", "nflximg.net", "nflxext.com", "nflxso.net",
    "youtube.com", "googlevideo.com", "ytimg.com", "spotify.com", "scdn.co",
    "whatsapp.com", "whatsapp.net", "apple.com", "mzstatic.com", "icloud.com",
    "microsoft.com", "windows.com", "live.com", "office.com", "xbox.com",
    "playstation.com", "nintendo.net", "roblox.com", "rbxcdn.com",
    # 23 Nov 2026: well-known analytics / advertising companies. A phone showed "Dangerous site blocked:
    # upload.luckyorange.net is a known scam, phishing or malware site". Lucky Orange records what visitors do
    # on a website: a tracker, rightly blocked, but not a scam. HaGeZi's threat feed names one host of each of
    # these; they stay blocked as trackers and only lose the scary label.
    "luckyorange.net", "luckyorange.com", "criteo.com", "criteo.net", "cnzz.com", "gemius.pl",
    "rambler.ru", "alimama.com",
    # Same day: the bigger threat feed names adclick.g.doubleclick.net - the address every tap on a Google ad
    # goes through - so each tap would have raised "Dangerous site blocked". The big advertising and
    # analytics names are trackers: blocked, never called a scam.
    "doubleclick.net", "googlesyndication.com", "googleadservices.com", "google-analytics.com",
    "googletagmanager.com", "googletagservices.com", "app-measurement.com", "adnxs.com",
    "amazon-adsystem.com", "scorecardresearch.com", "taboola.com", "outbrain.com", "hotjar.com",
    "mouseflow.com", "fullstory.com", "clarity.ms", "appsflyer.com", "adjust.com", "branch.io",
    # 28 Nov 2026 audit against the 100,000 most-used names: real businesses and services that a threat
    # list names (a crypto exchange next to the miners, betting brands, an affiliate network, a newsletter
    # tool...). Whatever the main filter does with them, they are never called a scam.
    "binance.us", "bithumb.com", "bitpanda.com", "bitpay.com", "changelly.com",
    "bet365.com", "betfair.com", "betway.com", "christianpost.com", "thaiticketmajor.com",
    "callrail.com", "forthnet.gr", "aquila.it", "sider.ai", "ulm.ac.id", "vkontakte.ru", "vk.com",
    "genspark.ai", "hubs.ly", "hubspot.com", "rebelmouse.net", "zycus.com", "anrdoezrs.net",
    "clickbank.net", "mailtrack.io", "sovendus-network.com",
]


def is_never_threat(domain: str) -> bool:
    d = domain.lower().strip(".")
    return any(d == a or d.endswith("." + a) for a in NEVER_THREAT)

# v1.10 optional "Strict scam protection": whole web endings (TLDs) that are
# mostly used for scams. Shipped as a small text list, applied on the phone
# ONLY when the user switches it on. These endings are never allowed in it,
# whatever the source says — blocking them would break the normal web.
RISKY_TLDS_SOURCE = "blocklists/hagezi/spam_tlds.txt"
NEVER_RISKY_TLDS = {
    "com", "net", "org", "edu", "gov", "mil", "int", "info", "io", "app", "dev",
    "co", "me", "tv", "eu", "uk", "co.uk", "nl", "mk", "de", "fr", "be", "at",
    "ch", "it", "es", "pt", "pl", "se", "no", "dk", "fi", "us", "ca", "au",
    "rs", "bg", "gr", "al", "si", "hr", "ba", "ro", "hu", "cz", "sk", "tr",
    "ru", "ua", "jp", "cn", "in", "br", "mx", "ar", "za", "nz", "ie", "lu",
    "org.mk", "com.mk", "gov.mk", "edu.mk", "net.mk", "xyz", "online", "site",
    "store", "shop", "tech", "cloud", "ai", "page", "blog", "news",
}

# Curated tracking-only endpoints that are ALWAYS blocked, whatever the
# upstream lists contain this week. Keep this tiny and tracking-only: never an
# app's core domain (verify_build.py's MUST_ALLOW enforces that). Added AFTER
# the allowlist, so an entry here is deliberate and wins.
ALWAYS_BLOCK_DOMAINS = [
    "connect.facebook.net",   # Meta Pixel / JS SDK loader on third-party sites
    "pixel.facebook.com",     # Meta Pixel beacon
    "an.facebook.com",        # Meta Audience Network (ads in other apps)
    "udc.yahoo.com",          # Yahoo "user data collection" telemetry — the one
                              # host the adblock.turtlecute.org test still caught
]

# --- Bloom filter parameters -------------------------------------------------
# p = target false-positive rate. Lower = fewer legit domains wrongly blocked,
# at the cost of a slightly bigger file and more hashes per lookup.
FALSE_POSITIVE_RATE = 1e-6      # ~1 in a million: very safe for a blocker
MAGIC = b"GBF1"                 # Guardian Bloom Filter, format v1


_HOST_CHARS = frozenset("abcdefghijklmnopqrstuvwxyz0123456789.-_")


def normalize(line: str):
    """Lowercase, trim, drop comments/blanks, keep only plausible domains."""
    s = line.strip().lower()
    if not s or s.startswith("#"):
        return None
    # UT1 domain files are bare domains, but be defensive: strip any protocol,
    # path, or port that might sneak in from other sources.
    for pfx in ("http://", "https://"):
        if s.startswith(pfx):
            s = s[len(pfx):]
    s = s.split("/")[0].split(":")[0].strip()
    # Canonical form only: no leading/trailing dots, no "*." wildcard prefix,
    # hostname characters only. The phone compares exact lowercase names with
    # no trailing dot (DnsPacket.parseQuery), so anything else is dead weight.
    s = s.strip(".")
    if s.startswith("*."):
        s = s[2:]
    if "." not in s or ".." in s or not all(c in _HOST_CHARS for c in s):
        return None
    # An IP address is not a domain: the app only ever checks looked-up NAMES,
    # so an IP entry (e.g. EasyPrivacy's 127.0.0.1) only wastes filter space.
    if s.replace(".", "").isdigit():
        return None
    return s


def read_category(cat: str):
    path = os.path.join(UT1, cat, "domains")
    if not os.path.isfile(path):
        return []
    out = []
    with open(path, "r", encoding="utf-8", errors="ignore") as f:
        for line in f:
            d = normalize(line)
            if d:
                out.append(d)
    return out


# ---- optional extra sources (only used if the user has downloaded them) -----
# Drop the downloaded files at these paths and re-run; missing ones are skipped.
EXTRA_SOURCES = {
    # name          : (relative path,                         format)
    "stevenblack":    ("blocklists/stevenblack/hosts",        "hosts"),
    "easyprivacy":    ("blocklists/easylist/easyprivacy.txt", "adblock"),
    "easylist":       ("blocklists/easylist/easylist.txt",    "adblock"),
    "oisd":           ("blocklists/oisd/oisd_big.txt",        "adblock"),  # optional, recommended
    # Step 1 additions — modern, low-false-positive, actively maintained:
    "hagezi_pro":     ("blocklists/hagezi/pro.txt",           "adblock"),  # HaGeZi Multi PRO
    "adguard_dns":    ("blocklists/adguard/dns.txt",          "adblock"),  # AdGuard DNS filter
    # Anti-bypass: hostnames of every public DoH resolver. Browsers (Brave/Chrome)
    # bootstrap "secure DNS" by resolving these through the SYSTEM resolver — us.
    # Sinkhole them and the browser silently falls back to normal DNS, which we
    # filter. Same idea as the Firefox use-application-dns.net canary, but for
    # every browser. Download:
    #   https://raw.githubusercontent.com/hagezi/dns-blocklists/main/adblock/doh.txt
    "hagezi_doh":     ("blocklists/hagezi/doh.txt",           "adblock"),  # DoH/DoT bypass
    # Improvement plan phase 1 — targeted at MEASURED gaps (social SDK 88%):
    "dandelion_am":   ("blocklists/dandelion/antimalware.txt","adblock"),  # Anti-Malware
    # "facebook_sdk" (jmdugan corporations/facebook/all) REMOVED: it's a hosts
    # file that blocks all of Facebook/Instagram/WhatsApp/Messenger — it only
    # ever contributed a handful of domains because it was parsed as the wrong
    # format. Meta trackers stay covered by the lists above. verify_build.py
    # now refuses any filter that blocks Meta's core apps.
    "nocoin":         ("blocklists/nocoin/hosts.txt",         "hosts"),    # cryptomining
    "phishing_army":  ("blocklists/phishing/phishing_army.txt","domains"), # phishing
    # v1.10 stronger malware protection (also feed the dangerous-site alert):
    # Nov 2026: "medium" instead of "mini" — 373k names instead of 189k; 176k of
    # them (malware, phishing, scam, botnet control) were not blocked before.
    # The full feed (1M+) would double the whole list for little extra.
    "hagezi_tif":     ("blocklists/hagezi/tif_medium.txt",    "adblock"),  # threat intel
    "urlhaus":        ("blocklists/urlhaus/hostfile.txt",     "hosts"),    # malware hosts
    # Nov 2026: abuse.ch ThreatFox — names malware phones home to (botnet control,
    # payload delivery). Same key as URLhaus; shared platforms filtered out.
    "threatfox":      ("blocklists/threatfox/hostfile.txt",   "hosts"),    # botnet / malware C2
    # Nov 2026: MetaMask's eth-phishing-detect — fake wallets, fake NFT/DeFi sites,
    # "connect your wallet" traps (~114k). Only ~2% were already covered by the
    # lists above. Shared platforms (github.io, blogspot…) appear only as the one
    # scam subdomain, never as the platform itself.
    "metamask":       ("blocklists/metamask/config.json",     "metamask"), # crypto scams
}


def read_risky_tlds(path):
    """'||cam^' lines -> 'cam'. Only bare web endings (one or two labels),
    never anything on NEVER_RISKY_TLDS. Returns a sorted list (may be empty)."""
    out = set()
    if not os.path.isfile(path):
        return []
    with open(path, "r", encoding="utf-8", errors="ignore") as f:
        for line in f:
            s = line.strip().lower()
            if not s.startswith("||") or not s.endswith("^"):
                continue
            t = s[2:-1]
            if not t or t.count(".") > 1 or t.startswith(".") or t.endswith("."):
                continue
            if not all(c in "abcdefghijklmnopqrstuvwxyz0123456789-." for c in t):
                continue
            if t in NEVER_RISKY_TLDS:
                continue
            out.add(t)
    return sorted(out)


def read_hosts(path):
    """hosts file format: '0.0.0.0 domain.com'."""
    out = []
    with open(path, "r", encoding="utf-8", errors="ignore") as f:
        for line in f:
            line = line.strip()
            if not line or line.startswith("#"):
                continue
            parts = line.split()
            if len(parts) >= 2 and parts[0] in ("0.0.0.0", "127.0.0.1"):
                d = normalize(parts[1])
                if d and d != "localhost":
                    out.append(d)
    return out


def read_adblock(path):
    """Extract DNS-safe domain rules from Adblock Plus syntax (EasyList /
    EasyPrivacy / OISD). We take only domain-anchored network rules like
    '||tracker.com^' and skip exceptions (@@), cosmetic rules (##), and any
    rule with a path or wildcard — those can't be safely applied at DNS level."""
    out = []
    cancelled = set()   # hosts whose rule this list itself cancels ($badfilter)
    with open(path, "r", encoding="utf-8", errors="ignore") as f:
        for line in f:
            s = line.strip()
            if not s or s[0] in "!#[":            # comment / metadata / cosmetic
                continue
            if s.startswith("@@"):                 # exception rule — never block
                continue
            if s.startswith("||") and "$" in s:
                opts = _options(s.split("$", 1)[1])
                # '$badfilter' CANCELS the matching rule ("stop blocking this").
                # Read naively it became a block: that is how ALL of
                # amazonaws.com (every AWS service) and the whole pl.ua zone
                # ended up blocked. Remember it, and drop the host below.
                if "badfilter" in opts:
                    host = s[2:].split("$", 1)[0].split("^", 1)[0]
                    d = normalize(host) if "/" not in host and "*" not in host else None
                    if d:
                        cancelled.add(d)
                    continue
                # Rules that MODIFY a request (strip a parameter, set CSP,
                # redirect to a stub, rewrite headers) don't block it at all.
                if opts & _NON_BLOCKING_OPTIONS:
                    continue
                # A rule for ONE KIND of request ('||otto.de^$ping' = only the
                # click beacons, '$image' = only pictures, '$script'...) leaves the
                # site itself alone. DNS can't tell request kinds apart, so taking it
                # blocked the whole site: otto.de, soundcloud.com, xing.com,
                # scholar.google.com (audit of 28 Nov 2026). '$popup' rules stay:
                # they name pop-under ad domains nobody opens on purpose.
                if _type_restricted(s.split("$", 1)[1]):
                    continue
            if "##" in s or "#@#" in s or "#?#" in s:   # element hiding
                continue
            if not s.startswith("||"):             # only domain-anchored rules
                continue
            body = s[2:]
            # drop the option suffix first (e.g. '||host^$third-party')
            d_i = body.find("$")
            if d_i != -1:
                # A rule limited to SPECIFIC sites ('$domain=a.com|b.com') means
                # "block this only while visiting a.com or b.com". DNS can't know
                # which site you're on, so applying it would block the host
                # EVERYWHERE — that's how akamaihd.net, cloudfront.net, t.co,
                # imgur.com, bit.ly and Firebase ended up fully blocked (from
                # e.g. '||akamaihd.net^$image,domain=globalnews.ca|nycgo.com').
                # Skip those. Exclusion-only lists ('domain=~a.com' = "everywhere
                # except a.com") still mean "block", so they're kept.
                if _site_restricted(body[d_i + 1:]):
                    continue
                body = body[:d_i]
            # A '/' before the host terminator means this is a PATH-specific rule
            # (e.g. '||google.com/pagead/ads.js' = block one script, not the site).
            # DNS can only block whole domains, so these must be skipped — otherwise
            # the bare domain (google.com) gets sinkholed. This matches the docstring.
            caret = body.find("^")
            slash = body.find("/")
            if slash != -1 and (caret == -1 or slash < caret):
                continue
            if caret != -1:                        # '||host^...'
                # Anything after the host terminator '^' makes it resource-specific
                # (e.g. '||paypal.com^*/pixel.gif' = block one pixel, not the bank).
                # DNS can't match a path/pattern, so skip rather than sinkhole the host.
                if body[caret + 1:] != "":
                    continue
                body = body[:caret]
            if "*" in body or body == "":          # wildcards: skip (not DNS-safe)
                continue
            d = normalize(body)
            if d:
                out.append(d)
    # Honour this list's own cancellations, wherever they appear in the file.
    return [d for d in out if d not in cancelled]


_NON_BLOCKING_OPTIONS = frozenset((
    "removeparam", "queryprune", "csp", "redirect", "redirect-rule", "rewrite",
    "replace", "cookie", "removeheader", "header", "permissions", "urltransform",
    "jsonprune", "referrerpolicy", "hls", "stealth", "empty", "mp4",
))


# Request kinds an Adblock rule can be limited to. '~image' (everything EXCEPT images)
# still means "block", so only the positive forms count; '$document' / '$all' mean the
# whole site and stay. 'popup' is deliberately not here (see read_adblock).
_RESOURCE_TYPES = frozenset((
    "script", "image", "stylesheet", "css", "object", "object-subrequest", "xmlhttprequest", "xhr",
    "subdocument", "frame", "ping", "beacon", "media", "font", "websocket", "webrtc", "other",
    "inline-script", "inline-font", "first-party", "1p",
))


def _type_restricted(options: str) -> bool:
    """True if the rule only applies to some kinds of request (see _RESOURCE_TYPES)."""
    pos = {o.strip().split("=", 1)[0].lower() for o in options.split(",") if o.strip() and not o.strip().startswith("~")}
    if pos & {"document", "doc", "all"}:
        return False
    return bool(pos & _RESOURCE_TYPES)


def _options(options: str) -> set:
    """Adblock option names, lowercased, without values or '~'."""
    return {o.strip().lstrip("~").split("=", 1)[0].lower() for o in options.split(",") if o.strip()}


def _site_restricted(options: str) -> bool:
    """True if Adblock options restrict the rule to particular sites."""
    for opt in options.split(","):
        opt = opt.strip()
        if opt.startswith("domain="):
            return any(d and not d.startswith("~") for d in opt[len("domain="):].split("|"))
    return False


def read_domains(path):
    """Bare-domain list format: one domain per line (Phishing Army, jmdugan)."""
    out = []
    with open(path, "r", encoding="utf-8", errors="ignore") as f:
        for line in f:
            d = normalize(line)
            if d:
                out.append(d)
    return out


def read_metamask(path):
    """MetaMask eth-phishing-detect config.json: the "blacklist" minus MetaMask's
    own "whitelist" (and anything under a whitelisted domain). Bad JSON = []."""
    try:
        with open(path, "r", encoding="utf-8") as f:
            cfg = json.load(f)
    except (OSError, ValueError):
        return []
    white = {normalize(w) for w in cfg.get("whitelist", []) if isinstance(w, str)} - {None}
    out = []
    for d in cfg.get("blacklist", []):
        d = normalize(d) if isinstance(d, str) else None
        if not d:
            continue
        p = d.split(".")
        if any(".".join(p[i:]) in white for i in range(len(p) - 1)):
            continue
        out.append(d)
    return out


# Nov 2026: the family filter was UT1 only, and adult sites got through (HaGeZi's
# NSFW list alone named ~50,000 that UT1 misses, 274 of them top-100k sites).
# These feed ONLY family.gbf, never the main filter. Picked for care, not size:
# hand-kept lists with few wrong blocks. Tried and left out: StevenBlack's porn
# extension (names kinopoisk.ru, yandex.by and a Danish newspaper) and
# blocklistproject (950k names, cosmopolitan.com among them).
FAMILY_EXTRA_SOURCES = {
    "hagezi_nsfw":     ("blocklists/hagezi/nsfw.txt",            "adblock"),  # adult
    "oisd_nsfw":       ("blocklists/oisd/oisd_nsfw.txt",         "adblock"),  # adult
    # "medium" = the gambling sites people really reach (~75k); the full list is
    # 690k mirror names for little extra.
    "hagezi_gambling": ("blocklists/hagezi/gambling_medium.txt", "adblock"),  # gambling
}


def read_extra_source(name):
    rel, fmt = (EXTRA_SOURCES.get(name) or FAMILY_EXTRA_SOURCES[name])
    path = os.path.join(ROOT, rel)
    if not os.path.isfile(path):
        return []
    if fmt == "hosts":
        return read_hosts(path)
    if fmt == "domains":
        return read_domains(path)
    if fmt == "metamask":
        return read_metamask(path)
    return read_adblock(path)


def covered_by_parent(domain: str, listed) -> bool:
    """True when a PARENT of [domain] is in [listed] (the domain itself doesn't count).
    Same walk as the app: every suffix that still has a dot ("a.b.c.com" -> "b.c.com", "c.com")."""
    p = domain.split(".")
    return any(".".join(p[i:]) in listed for i in range(1, len(p) - 1))


def prune_covered(domains: set) -> set:
    """Nov 2026: drop every name a listed parent already blocks.

    The app checks a looked-up name AND each of its parents, so with "tracker.com" listed,
    "a.tracker.com" and "b.x.tracker.com" add nothing: about one entry in ten was such a double.
    Removing them changes nothing that is blocked; the filter gets smaller and its (already tiny)
    false-positive count drops with it."""
    return {d for d in domains if not covered_by_parent(d, domains)}


def bloom_params(n: int, p: float):
    """Return (m_bits, k_hashes) for n items at false-positive rate p."""
    if n <= 0:
        return 8, 1
    m = math.ceil(-(n * math.log(p)) / (math.log(2) ** 2))
    m = max(m, 8)
    k = max(1, round((m / n) * math.log(2)))
    return int(m), int(k)


def build_bloom(domains, m_bits, k):
    """Kirsch-Mitzenmacher double hashing over SHA-256. Documented so the
    Android side can reproduce lookups exactly."""
    ba = bytearray((m_bits + 7) // 8)
    for d in domains:
        h = hashlib.sha256(d.encode("utf-8")).digest()
        h1 = int.from_bytes(h[0:8],  "little")
        h2 = int.from_bytes(h[8:16], "little")
        for i in range(k):
            idx = (h1 + i * h2) % m_bits
            ba[idx >> 3] |= (1 << (idx & 7))
    return ba


def write_gbf(path, m_bits, k, n, ba):
    with open(path, "wb") as f:
        f.write(MAGIC)
        f.write(struct.pack("<I", k))        # uint32 num hashes
        f.write(struct.pack("<Q", m_bits))   # uint64 bit count
        f.write(struct.pack("<Q", n))        # uint64 items inserted
        f.write(bytes(ba))


def ensure_ut1_extracted():
    """The extracted UT1 tree is ~141 MB (too big to copy between PCs). So we
    transfer only the ~25 MB blacklists.tar.gz and extract it here on demand."""
    if os.path.isdir(UT1):
        return
    archive = os.path.join(ROOT, "blocklists", "ut1", "blacklists.tar.gz")
    if not os.path.isfile(archive):
        sys.exit("ERROR: neither the UT1 folder nor blacklists.tar.gz was found "
                 "at blocklists/ut1/. Download the archive and put it there.")
    print("UT1 not extracted yet — extracting %s ..." % archive)
    with tarfile.open(archive, "r:gz") as tar:
        # filter="data" (audit of 26 Oct): no "../" names, absolute paths, device files or links out of the
        # folder — a tampered third-party archive can then not overwrite our own build scripts
        tar.extractall(os.path.join(ROOT, "blocklists", "ut1"), filter="data")
    print("Extracted.")


def main():
    os.makedirs(OUT, exist_ok=True)
    ensure_ut1_extracted()
    if not os.path.isdir(UT1):
        sys.exit("ERROR: UT1 lists not found at %s" % UT1)

    print("Reading UT1 protection categories...")
    per_cat = {}
    all_domains = set()
    must = set(MUST_ALLOW)
    named_by = {}                      # must-allow site -> the sources that name it (for the log)
    def note_must(source, doms):
        for d in must.intersection(doms):
            named_by.setdefault(d, []).append(source)
    for cat in PROTECTION_CATEGORIES:
        doms = read_category(cat)
        per_cat[cat] = len(doms)
        all_domains.update(doms)
        note_must("ut1:" + cat, doms)
        print("  %-16s %8d" % (cat, len(doms)))

    print("\nReading extra sources (skipped if not downloaded yet)...")
    for name in EXTRA_SOURCES:
        doms = read_extra_source(name)
        per_cat[name] = len(doms)
        if doms:
            all_domains.update(doms)
            note_must(name, doms)
            print("  %-16s %8d" % (name, len(doms)))
        else:
            print("  %-16s   (not present — skipped)" % name)

    print("\nApplying NEVER-BLOCK allowlist (UT1 banks / financial / whitelists)...")
    allow = set()
    for cat in ALLOWLIST_CATEGORIES:
        allow.update(read_category(cat))
    allow.update(ALLOWLIST_DOMAINS)
    # Nov 2026: a source naming a must-work site exactly (MetaMask: sites.google.com,
    # then storage.googleapis.com) no longer stops the weekly update — it's kept off
    # the list here and named in the log. verify_build.py still refuses a build that
    # blocks one of them another way (e.g. a whole parent domain).
    shielded = sorted(all_domains & set(MUST_ALLOW))
    if shielded:
        print("  kept off (named by a source, but must always work): "
              + ", ".join("%s [%s]" % (d, "+".join(named_by.get(d, ["?"]))) for d in shielded))
    allow.update(MUST_ALLOW)
    before = len(all_domains)
    all_domains -= allow
    print("  allowlist: %d domains ; removed %d from blocklist"
          % (len(allow), before - len(all_domains)))
    added = [d for d in ALWAYS_BLOCK_DOMAINS if d not in all_domains]
    all_domains.update(ALWAYS_BLOCK_DOMAINS)
    per_cat["curated_always_block"] = len(ALWAYS_BLOCK_DOMAINS)
    print("  curated always-block: %d domains (%d not already listed)"
          % (len(ALWAYS_BLOCK_DOMAINS), len(added)))

    listed = len(all_domains)                 # every different name the sources list
    raw_total = sum(per_cat.values())
    print("\nMerged + deduplicated: %d unique domains (from %d raw)" % (listed, raw_total))
    full_domains = all_domains                # the dangerous-site set below is cut from the full list
    all_domains = prune_covered(full_domains)
    n = len(all_domains)                      # what the filter stores
    print("Already covered by a listed parent: %d (%.1f%%) -> %d stored"
          % (listed - n, 100.0 * (listed - n) / max(1, listed), n))
    removed = sorted(full_domains - all_domains)
    with open(os.path.join(OUT, "pruned-sample.txt"), "w") as f:      # for the verifier: these must stay blocked
        f.write("\n".join(removed[::max(1, len(removed) // 20000)]))

    domains = sorted(all_domains)
    m_bits, k = bloom_params(n, FALSE_POSITIVE_RATE)
    size_mb = ((m_bits + 7) // 8) / (1024 * 1024)
    print("Bloom filter: m=%d bits (%.2f MB), k=%d hashes, target FP=%.0e"
          % (m_bits, size_mb, k, FALSE_POSITIVE_RATE))

    print("Building filter...")
    t0 = time.time()
    ba = build_bloom(domains, m_bits, k)
    write_gbf(os.path.join(OUT, "guardian-default.gbf"), m_bits, k, n, ba)
    with open(os.path.join(OUT, "guardian-default.gbf"), "rb") as f:
        gbf_sha256 = hashlib.sha256(f.read()).hexdigest()

    # Dangerous-site filter (see THREAT_CATEGORIES). Built from the same parsed
    # sources, restricted to what survived the allowlist (so it can never flag
    # a domain the main filter doesn't block).
    threats = set()
    for cat in THREAT_CATEGORIES:
        threats.update(read_category(cat))
    for name in THREAT_EXTRA_SOURCES:
        threats.update(read_extra_source(name))
    threats &= full_domains
    threats = {d for d in threats if not is_never_threat(d)}      # v1.14.5: see NEVER_THREAT
    threats_listed = len(threats)
    threats = sorted(prune_covered(threats))                      # doubles inside the dangerous-site set only
    t_m, t_k = bloom_params(len(threats), FALSE_POSITIVE_RATE)
    write_gbf(os.path.join(OUT, "threats.gbf"), t_m, t_k, len(threats), build_bloom(threats, t_m, t_k))
    with open(os.path.join(OUT, "threats.gbf"), "rb") as f:
        threats_sha256 = hashlib.sha256(f.read()).hexdigest()
    with open(os.path.join(OUT, "threat-domains.txt"), "w") as f:
        f.write("\n".join(threats))
    print("Dangerous-site filter: %d domains, %.2f MB" % (len(threats), ((t_m + 7) // 8) / (1024 * 1024)))

    # v1.14 family filter: its own file, never merged into the default filter.
    family = set()
    for cat in FAMILY_CATEGORIES:
        family.update(read_category(cat))
    family_ut1 = len(family)
    print("\nFamily filter sources (UT1 categories: %d)..." % family_ut1)
    for name in FAMILY_EXTRA_SOURCES:
        doms = read_extra_source(name)
        per_cat[name] = len(doms)
        if doms:
            fresh = sum(1 for d in doms if d not in family and not covered_by_parent(d, family))
            family.update(doms)
            print("  %-16s %8d  (%d not blocked before)" % (name, len(doms), fresh))
        else:
            print("  %-16s   (not present — skipped)" % name)
    f_shielded = sorted(family & set(FAMILY_MUST_ALLOW))
    if f_shielded:
        print("  kept off the family list (must always work): " + ", ".join(f_shielded))
    family -= allow
    family -= set(FAMILY_MUST_ALLOW)
    family_listed = len(family)
    # how many family names the main filter blocks anyway (itself or a parent). Counted, not removed:
    # the two files reach a phone on different days, so each has to stand on its own.
    family_in_main = sum(1 for d in family if d in full_domains or covered_by_parent(d, full_domains))
    family = sorted(prune_covered(family))
    print("Family list: %d listed, %d already covered by a listed parent, %d also blocked by the main filter"
          % (family_listed, family_listed - len(family), family_in_main))
    f_m, f_k = bloom_params(len(family), FAMILY_FALSE_POSITIVE_RATE)
    write_gbf(os.path.join(OUT, "family.gbf"), f_m, f_k, len(family), build_bloom(family, f_m, f_k))
    with open(os.path.join(OUT, "family.gbf"), "rb") as f:
        family_sha256 = hashlib.sha256(f.read()).hexdigest()
    with open(os.path.join(OUT, "family-sample.txt"), "w") as f:      # a sample for the verifier, not the list
        f.write("\n".join(family[::max(1, len(family) // 20000)]))
    print("Family filter: %d domains, %.2f MB" % (len(family), ((f_m + 7) // 8) / (1024 * 1024)))

    # Stalkerware list: a plain copy of UT1's category, shipped to the app so it
    # can WARN about spyware (the main filter already blocks these domains).
    stalk = sorted(set(read_category("stalkerware")))
    stalk_text = "\n".join(stalk) + "\n"
    with open(os.path.join(OUT, "stalkerware.txt"), "w") as f:
        f.write(stalk_text)
    stalk_sha256 = hashlib.sha256(stalk_text.encode("utf-8")).hexdigest()
    print("Stalkerware list: %d domains" % len(stalk))

    # v1.10 risky web endings for the optional strict mode. If the source
    # didn't download, nothing is written and the manifest has no hash, so
    # phones simply keep the list they already have.
    risky = read_risky_tlds(os.path.join(ROOT, RISKY_TLDS_SOURCE))
    risky_sha256 = ""
    risky_path = os.path.join(OUT, "risky-tlds.txt")
    if risky:
        risky_text = "\n".join(risky) + "\n"
        with open(risky_path, "w") as f:
            f.write(risky_text)
        risky_sha256 = hashlib.sha256(risky_text.encode("utf-8")).hexdigest()
        print("Risky web endings (strict mode): %d" % len(risky))
    else:
        if os.path.exists(risky_path):
            os.remove(risky_path)
        print("Risky web endings: source missing — skipped")
    build_s = time.time() - t0

    with open(os.path.join(OUT, "merged-domains.txt"), "w") as f:
        f.write("\n".join(domains))

    manifest = {
        "format": "GBF1",
        "built_at": time.strftime("%Y-%m-%d %H:%M:%S"),
        "false_positive_target": FALSE_POSITIVE_RATE,
        "sha256": gbf_sha256,   # app verifies downloads against this
        "stalkerware_sha256": stalk_sha256,
        "threats_sha256": threats_sha256,
        "threats_domains": len(threats),
        "stalkerware_domains": len(stalk),
        "risky_tlds_sha256": risky_sha256,
        "risky_tlds": len(risky),
        "family_sha256": family_sha256,          # v1.14: published as a release asset, not in the APK
        "family_domains": len(family),
        "family_fp_target": FAMILY_FALSE_POSITIVE_RATE,
        "family_bloom": {"m_bits": f_m, "k_hashes": f_k},
        "bloom": {"m_bits": m_bits, "k_hashes": k,
                  "size_mb": round(size_mb, 3), "items": n},
        "unique_domains": n,                     # stored in the filter (doubles under a listed parent removed)
        "listed_domains": listed,                # every different name the sources list; all of them are blocked
        "threats_listed": threats_listed,
        "family_listed": family_listed,
        "family_also_in_main": family_in_main,   # so "main + family" can be counted without doubles
        "raw_total": raw_total,
        "protection_categories": {c: per_cat[c] for c in PROTECTION_CATEGORIES},
        "extra_sources": {name: per_cat.get(name, 0) for name in EXTRA_SOURCES},
        "family_sources": {name: per_cat.get(name, 0) for name in FAMILY_EXTRA_SOURCES},
        "curated_always_block": len(ALWAYS_BLOCK_DOMAINS),
        "hashing": "SHA-256 -> h1=LE(bytes0-7), h2=LE(bytes8-15); "
                   "idx_i=(h1 + i*h2) mod m, i in 0..k-1",
    }
    with open(os.path.join(OUT, "manifest.json"), "w") as f:
        json.dump(manifest, f, indent=2)

    with open(os.path.join(OUT, "build-report.txt"), "w") as f:
        f.write("Guardian blocklist build report\n")
        f.write("Built: %s\n\n" % manifest["built_at"])
        f.write("Protection categories (on by default):\n")
        for c in PROTECTION_CATEGORIES:
            f.write("  %-16s %8d\n" % (c, per_cat[c]))
        f.write("\nExtra sources:\n")
        for name in EXTRA_SOURCES:
            f.write("  %-16s %8d\n" % (name, per_cat.get(name, 0)))
        f.write("\nFamily-filter-only sources:\n")
        for name in FAMILY_EXTRA_SOURCES:
            f.write("  %-16s %8d\n" % (name, per_cat.get(name, 0)))
        f.write("\nUnique domains after dedupe: %d (from %d raw)\n" % (listed, raw_total))
        f.write("Stored in the filter: %d (%d were doubles under a listed parent)\n" % (n, listed - n))
        f.write("Bloom filter: %.2f MB, k=%d, FP target %.0e\n"
                % (size_mb, k, FALSE_POSITIVE_RATE))
        f.write("Build time: %.1fs\n" % build_s)

    print("Done in %.1fs. Output in %s" % (build_s, OUT))


if __name__ == "__main__":
    main()
