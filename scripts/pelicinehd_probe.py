#!/usr/bin/env python3
"""Sonda de diagnóstico para PeliCineHD: mide qué le responde el sitio a cada cliente.

Compara el cliente HTTP nativo (OkHttp / urllib), Chrome de escritorio, Chrome móvil y
WebView de Android (`; wv`), y revisa si hay un WAF (Cloudflare, DDoS-Guard, Sucuri…)
delante del WordPress y cómo se manifiesta.
"""

from __future__ import annotations

import http.client
import json
import ssl
import sys
import urllib.error
import urllib.request
from urllib.parse import urlsplit

BASE = "https://pelicinehd.com"

UAS = {
    "curl": "curl/8.5.0",
    "python-urllib": "Python-urllib/3.11",
    "chrome-desktop": (
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) "
        "Chrome/131.0.0.0 Safari/537.36"
    ),
    "chrome-android": (
        "Mozilla/5.0 (Linux; Android 14; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) "
        "Chrome/131.0.0.0 Mobile Safari/537.36"
    ),
    "webview-android": (
        "Mozilla/5.0 (Linux; Android 14; Pixel 7; wv) AppleWebKit/537.36 (KHTML, like Gecko) "
        "Version/4.0 Chrome/131.0.0.0 Mobile Safari/537.36"
    ),
    "cloudstream": "Cloudstream/4.5.0",
}

MARKERS = [
    "id=\"challenge-form\"",
    "id=\"cf-challenge-running\"",
    "window._cf_chl_opt",
    "challenges.cloudflare.com/turnstile",
    "/cdn-cgi/challenge-platform/",
    "cf-turnstile",
    "<title>Just a moment",
    "<title>Un momento",
    "<title>Attention Required",
    "id=\"cf-error-details\"",
    "Enable JavaScript and cookies to continue",
    "Checking your browser",
    "Comprobando tu navegador",
    "DDoS-Guard",
    "sucuri",
    "Incapsula",
    "WordPress",
]

INTERESTING_HEADERS = (
    "server",
    "cf-ray",
    "cf-cache-status",
    "cf-mitigated",
    "content-type",
    "content-length",
    "location",
    "set-cookie",
    "x-powered-by",
    "x-litespeed-cache",
    "x-sucuri-id",
    "x-ddos",
    "date",
    "vary",
)


def fetch(url: str, ua: str, extra: dict[str, str] | None = None) -> dict:
    headers = {
        "User-Agent": ua,
        "Accept": "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
        "Accept-Language": "es-MX,es;q=0.9,en;q=0.8",
        "Accept-Encoding": "identity",
        "Connection": "close",
    }
    headers.update(extra or {})
    ctx = ssl.create_default_context()
    request = urllib.request.Request(url, headers=headers)
    try:
        with urllib.request.urlopen(request, timeout=40, context=ctx) as response:
            body = response.read(400_000).decode("utf-8", "replace")
            info = {
                "status": response.status,
                "final_url": response.geturl(),
                "headers": {k.lower(): v for k, v in response.getheaders() if k.lower() in INTERESTING_HEADERS},
                "bytes": len(body),
                "title": _title(body),
                "markers": [m for m in MARKERS if m.lower() in body.lower()],
                "head": body[:160].replace("\n", " "),
            }
            info["cookies"] = sorted(
                {
                    cookie.split("=", 1)[0].strip()
                    for cookie in response.headers.get_all("Set-Cookie") or []
                    if "=" in cookie
                }
            )
            return info
    except urllib.error.HTTPError as error:
        body = error.read(200_000).decode("utf-8", "replace")
        return {
            "status": error.code,
            "final_url": url,
            "headers": {k.lower(): v for k, v in error.headers.items() if k.lower() in INTERESTING_HEADERS},
            "bytes": len(body),
            "title": _title(body),
            "markers": [m for m in MARKERS if m.lower() in body.lower()],
            "head": body[:160].replace("\n", " "),
        }
    except Exception as error:  # noqa: BLE001
        return {"error": f"{type(error).__name__}: {error}"}


def _title(body: str) -> str:
    lower = body.lower()
    start = lower.find("<title")
    if start < 0:
        return ""
    start = lower.find(">", start) + 1
    end = lower.find("</title>", start)
    return body[start:end].strip()[:120] if end > 0 else ""


def raw_tls_probe() -> None:
    """Comprueba certificado y si el host responde sin SNI/Host (típico de CDN)."""
    host = urlsplit(BASE).hostname
    try:
        ctx = ssl.create_default_context()
        with ctx.wrap_socket(__import__("socket").create_connection((host, 443), timeout=20), server_hostname=host) as s:
            cert = s.getpeercert()
            print("tls:", json.dumps({
                "issuer": dict(x[0] for x in cert.get("issuer", [])),
                "subject": dict(x[0] for x in cert.get("subject", [])),
                "san": [v for k, v in cert.get("subjectAltName", []) if k == "DNS"][:8],
            }, ensure_ascii=False))
    except Exception as error:  # noqa: BLE001
        print("tls error:", error)

    for path in ("/cdn-cgi/trace", "/robots.txt"):
        conn = http.client.HTTPSConnection(host, timeout=20)
        try:
            conn.request("GET", path, headers={"User-Agent": UAS["chrome-desktop"], "Connection": "close"})
            response = conn.getresponse()
            body = response.read(2000).decode("utf-8", "replace")
            print(path, "->", response.status, {k.lower(): v for k, v in response.getheaders() if k.lower() in ("server", "cf-ray", "content-type")}, body[:200].replace("\n", " "))
        except Exception as error:  # noqa: BLE001
            print(path, "error:", error)
        finally:
            conn.close()


def main() -> int:
    targets = sys.argv[1:] or ["/", "/peliculas/", "/wp-json/wp/v2/posts?per_page=1", "/?s=accion"]
    for path in targets:
        url = BASE + path
        print(f"\n===== {url}")
        for name, ua in UAS.items():
            info = fetch(url, ua)
            print(f"  {name}: {json.dumps(info, ensure_ascii=False)[:900]}")

    print("\n===== variantes que podrían no estar detrás del reto")
    variants = [
        ("www", "https://www.pelicinehd.com/", {}),
        ("http", "http://pelicinehd.com/", {}),
        ("rss", BASE + "/?feed=rss2", {}),
        ("sitemap", BASE + "/wp-sitemap.xml", {}),
        ("json-accept", BASE + "/wp-json/wp/v2/posts?per_page=1", {"Accept": "application/json"}),
        ("ajax-get", BASE + "/wp-admin/admin-ajax.php?action=action_select_season&season=1&post=1", {"X-Requested-With": "XMLHttpRequest", "Referer": BASE + "/"}),
        ("robots-google", BASE + "/robots.txt", {}),
        ("cdn-cgi", BASE + "/cdn-cgi/trace", {}),
    ]
    for name, url, extra in variants:
        info = fetch(url, UAS["chrome-desktop"], extra)
        print(f"  {name}: {json.dumps(info, ensure_ascii=False)[:600]}")

    print("\n===== mirrors candidatos")
    for host in (
        "pelicinehd.net",
        "pelicinehd.tv",
        "pelicinehd.la",
        "pelicinehd.vip",
        "pelicinehd.org",
        "pelicinehd.info",
        "pelicinehdonline.com",
    ):
        info = fetch(f"https://{host}/", UAS["chrome-desktop"])
        print(f"  {host}: {json.dumps(info, ensure_ascii=False)[:400]}")

    print("\n===== cabeceras específicas")
    raw_tls_probe()
    return 0


if __name__ == "__main__":
    sys.exit(main())
