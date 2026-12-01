"""Diagnóstico de solo lectura para allcalidad.re.

No envía formularios, no crea cuentas y no imprime cookies ni tokens.
Imprime estructura (clases, selectores, claves JSON y hostnames) para construir
el complemento de CloudStream con datos reales.
"""
from __future__ import annotations

import gzip
import json
import re
import sys
from html import unescape
from urllib.error import HTTPError, URLError
from urllib.parse import quote, urlsplit
from urllib.request import Request, urlopen

ROOT = "https://allcalidad.re"
API = ROOT + "/api/rest"
UA = (
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
    "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
)
HEADERS = {
    "User-Agent": UA,
    "Accept": "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
    "Accept-Language": "es-419,es;q=0.9,en;q=0.8",
    "Accept-Encoding": "gzip",
}

MAX_BYTES = 3 * 1024 * 1024


def fetch(url: str, referer: str | None = None, timeout: int = 25) -> tuple[int, str, str]:
    headers = dict(HEADERS)
    if referer:
        headers["Referer"] = referer
    request = Request(url, headers=headers)
    try:
        with urlopen(request, timeout=timeout) as response:
            raw = response.read(MAX_BYTES)
            if response.headers.get("Content-Encoding", "").lower() == "gzip":
                try:
                    raw = gzip.decompress(raw)
                except OSError:
                    pass
            text = raw.decode("utf-8", "replace")
            return response.status, response.url, text
    except HTTPError as error:
        body = ""
        try:
            body = error.read(MAX_BYTES).decode("utf-8", "replace")
        except Exception:  # noqa: BLE001
            pass
        return error.code, url, body


def notice(payload: dict) -> None:
    text = json.dumps(payload, ensure_ascii=True)[:6000]
    print("::notice::" + text.replace("%", "%25"), flush=True)


def brief(html: str, limit: int = 2600) -> str:
    text = re.sub(r">\s+<", "><", html)
    text = re.sub(r"\s+", " ", text)
    return text[:limit]


def first_match(pattern: str, text: str, group: int = 0) -> str:
    found = re.search(pattern, text, re.S)
    if not found:
        return ""
    return found.group(group)


def class_tokens(html: str) -> list[str]:
    tokens: dict[str, int] = {}
    for match in re.finditer(r'class="([^"]{1,160})"', html):
        for token in match.group(1).split():
            if len(token) > 2:
                tokens[token] = tokens.get(token, 0) + 1
    ordered = sorted(tokens.items(), key=lambda kv: -kv[1])
    return [f"{name}({count})" for name, count in ordered[:28]]


def card_probe(path: str) -> None:
    url = ROOT + path
    status, final_url, html = fetch(url)
    payload: dict = {
        "kind": "page",
        "path": path,
        "status": status,
        "final_url": final_url.split("?")[0],
        "size": len(html),
        "title": unescape(first_match(r"<title>(.*?)</title>", html))[:90],
    }
    if status != 200 or not html:
        notice(payload)
        return
    try:
        from bs4 import BeautifulSoup
    except ImportError:
        payload["error"] = "beautifulsoup4 no disponible"
        notice(payload)
        return

    soup = BeautifulSoup(html, "html.parser")
    candidates = []
    for selector in ("article", "div.post", "div.item", "li.post", "div.movie", "div.card"):
        found = soup.select(selector)
        if found:
            candidates.append((selector, len(found)))
    payload["candidates"] = candidates[:6]

    cards = soup.select("article")
    if not cards:
        cards = soup.select("div.post")
    payload["card_count"] = len(cards)
    if cards:
        sample = cards[0]
        payload["card_html"] = brief(str(sample), 2000)
        payload["card_classes"] = sample.get("class")
        links = [a.get("href") for a in sample.find_all("a", href=True)][:4]
        payload["card_links"] = [link for link in links if link][:4]
        image = sample.find("img")
        if image:
            payload["card_img"] = {
                "src": image.get("src"),
                "data-src": image.get("data-src"),
                "data-lazy-src": image.get("data-lazy-src"),
                "class": image.get("class"),
                "alt": (image.get("alt") or "")[:80],
            }
        for tag in ("h2", "h3", "h4", "p", "span"):
            node = sample.find(tag)
            if node is not None:
                payload[f"card_{tag}"] = {
                    "class": node.get("class"),
                    "text": node.get_text(" ", strip=True)[:90],
                }
    payload["classes"] = class_tokens(html)
    pager = []
    for node in soup.select("a.next, a.nextpostslink, .pagination a, .page-numbers, nav a"):
        text = node.get_text(" ", strip=True)[:24]
        if text:
            pager.append({"text": text, "href": node.get("href"), "class": node.get("class")})
        if len(pager) >= 6:
            break
    payload["pager"] = pager
    notice(payload)


def detail_probe(path: str) -> None:
    url = ROOT + path
    status, final_url, html = fetch(url)
    payload: dict = {
        "kind": "detail",
        "path": path,
        "status": status,
        "final_url": final_url.split("?")[0],
        "size": len(html),
    }
    if status != 200 or not html:
        notice(payload)
        return
    try:
        from bs4 import BeautifulSoup
    except ImportError:
        notice(payload)
        return

    soup = BeautifulSoup(html, "html.parser")
    payload["body_class"] = soup.body.get("class") if soup.body else None
    payload["h1"] = (soup.find("h1").get_text(" ", strip=True)[:90] if soup.find("h1") else None)
    payload["poster"] = first_match(r'"poster":"([^"]+)"', html) or first_match(
        r'class="[^"]*poster[^"]*"[^>]*>\s*<img[^>]+src="([^"]+)"', html
    )
    for key in ("runtime", "rating", "release_date", "genres"):
        found = re.search(r'"%s":(\[[^\]]*\]|"[^"]*"|[0-9.]+)' % key, html)
        if found:
            payload["json_" + key] = found.group(1)[:120]
    payload["classes"] = class_tokens(html)
    payload["player_markers"] = {
        "embedsOrder": bool(re.search(r"embedsOrder", html)),
        "player_option": bool(re.search(r"player[-_]option", html, re.I)),
        "data-embed": bool(re.search(r"data-(?:embed|url|src)=", html)),
        "episode_item": bool(re.search(r"episod", html, re.I)),
    }
    for pattern in (
        r'<div[^>]+id="[^"]*(?:seasons|episodes|temporada)[^"]*"[^>]*>',
        r'<div[^>]+class="[^"]*(?:seasons|episodes|temporadas)[^"]*"[^>]*>',
        r'<ul[^>]+class="[^"]*(?:episodes|episod)[^"]*"[^>]*>',
    ):
        found = re.search(pattern, html, re.I)
        if found:
            payload.setdefault("episode_markers", []).append(found.group(0)[:180])
    episode_block = first_match(
        r'(<div[^>]+class="[^"]*episod[^"]*"[^>]*>.{0,1400})', html
    )
    if episode_block:
        payload["episode_html"] = brief(episode_block, 1200)
    if "series/" in final_url or "temporada" in html.lower():
        payload["season_links"] = list(
            dict.fromkeys(re.findall(r'href="([^"]*/temporada/[^"]+)"', html))
        )[:6]
    notice(payload)


def api_probe(label: str, url: str, expect: str = "") -> None:
    status, final_url, body = fetch(url)
    payload: dict = {"kind": "api", "label": label, "url": url, "status": status}
    try:
        parsed = json.loads(body)
    except Exception:  # noqa: BLE001
        payload["not_json"] = body[:400]
        notice(payload)
        return
    payload["error"] = parsed.get("error")
    payload["message"] = (parsed.get("message") or "")[:200]
    payload["data_type"] = type(parsed.get("data")).__name__
    data = parsed.get("data")
    if isinstance(data, dict):
        payload["data_keys"] = sorted(data.keys())[:20]
        posts = data.get("posts")
        if isinstance(posts, list):
            payload["posts"] = len(posts)
            if posts:
                payload["post_keys"] = sorted(posts[0].keys())[:28]
                payload["post_sample"] = {
                    key: posts[0].get(key)
                    for key in ("_id", "title", "slug", "type", "runtime", "rating", "release_date", "years", "quality")
                    if key in posts[0]
                }
                payload["images_sample"] = posts[0].get("images")
        pagination = data.get("pagination")
        if isinstance(pagination, dict):
            payload["pagination"] = pagination
        embeds = data.get("embeds")
        if isinstance(embeds, list):
            payload["embeds"] = [
                {
                    "host": urlsplit(item.get("url", "")).hostname,
                    "path": urlsplit(item.get("url", "")).path[:60],
                    "lang": item.get("lang"),
                    "quality": item.get("quality"),
                }
                for item in embeds[:8]
                if isinstance(item, dict)
            ]
            payload["embed_keys"] = sorted(embeds[0].keys()) if embeds else []
        downloads = data.get("downloads")
        if isinstance(downloads, list) and downloads:
            payload["download_keys"] = sorted(downloads[0].keys())
            payload["download_hosts"] = list(
                dict.fromkeys(
                    urlsplit(item.get("url", "")).hostname or "magnet"
                    for item in downloads[:8]
                )
            )
    elif isinstance(data, list):
        payload["items"] = len(data)
        if data and isinstance(data[0], dict):
            payload["item_keys"] = sorted(data[0].keys())[:30]
            payload["item_sample"] = {
                key: data[0].get(key)
                for key in ("_id", "title", "slug", "type", "season_number", "episode_number", "show_id", "runtime")
                if key in data[0]
            }
    notice(payload)


def unpack_packer(html: str) -> str | None:
    match = re.search(
        r"eval\(function\(p,a,c,k,e,[dr]\)\{.*?}\('(.*?)',(\d+),(\d+),'(.*?)'\.split\('\|'\)",
        html,
        re.S,
    )
    if not match:
        return None
    payload, radix, count, words = match.group(1), int(match.group(2)), int(match.group(3)), match.group(4)
    payload = payload.replace("\\'", "'").replace("\\\\", "\\")
    dictionary = words.split("|")
    base = "0123456789abcdefghijklmnopqrstuvwxyz"

    def encode(value: int) -> str:
        if value < radix:
            return "" if value < 0 else base[value]
        return encode(value // radix) + base[value % radix]

    table = {}
    for index in range(count):
        key = encode(index)
        word = dictionary[index] if index < len(dictionary) else ""
        table[key] = word or key
    return re.sub(r"\b\w+\b", lambda m: table.get(m.group(0), m.group(0)), payload)


def vimeos_probe(embed_url: str, referer: str) -> None:
    payload: dict = {"kind": "vimeos", "host": urlsplit(embed_url).hostname}
    status, final_url, html = fetch(embed_url, referer=referer)
    payload["status"] = status
    payload["size"] = len(html)
    payload["has_eval"] = "eval(function(p,a,c,k,e" in html
    payload["has_links"] = "links" in html
    unpacked = unpack_packer(html) or ""
    payload["unpacked_size"] = len(unpacked)
    hls = re.findall(r"(https?://[^\s\"'<>]+\.m3u8[^\s\"'<>]*)", unpacked)
    candidates = list(dict.fromkeys(hls))[:4]
    payload["hls_count"] = len(candidates)
    payload["hls_hosts"] = [urlsplit(item).hostname for item in candidates]
    payload["hls_query_keys"] = [
        sorted({part.split("=")[0] for part in urlsplit(item).query.split("&") if part})
        for item in candidates
    ]
    payload["tracks"] = re.findall(r'label\s*:\s*"([^"]{1,24})"', unpacked)[:6]
    if candidates:
        head_status, head_url, head_body = fetch(candidates[0], referer=final_url)
        payload["head_status"] = head_status
        payload["head_prefix"] = head_body[:80]
        payload["head_is_hls"] = "#EXTM3U" in head_body[:4000]
    notice(payload)


def videoapp_probe(embed_url: str, referer: str) -> None:
    payload: dict = {"kind": "videoapp", "host": urlsplit(embed_url).hostname}
    status, final_url, html = fetch(embed_url, referer=referer)
    payload["status"] = status
    payload["size"] = len(html)
    payload["iframe"] = re.findall(r'<iframe[^>]+src="([^"]+)"', html)[:3]
    payload["script_hosts"] = list(
        dict.fromkeys(
            urlsplit(item).hostname
            for item in re.findall(r'https?://[^\s"\'<>]+\.js[^\s"\'<>]*', html)
            if urlsplit(item).hostname
        )
    )[:10]
    payload["api_hosts"] = list(
        dict.fromkeys(
            urlsplit("https://" + item).hostname
            for item in re.findall(r'["\'](?:https?:)?//([a-z0-9.-]*videoapi[a-z0-9.-]*)', html)
        )
    )[:6]
    payload["endpoint_hints"] = list(
        dict.fromkeys(re.findall(r'["\'](/[a-z0-9/_.-]{3,40}(?:api|play|source|stream)[a-z0-9/_.-]{0,30})["\']', html, re.I))
    )[:10]
    notice(payload)


FIXTURES = {
    "listing_movies": f"{API}/listing?page=1&post_type=movies&posts_per_page=3",
    "listing_tvshows": f"{API}/listing?page=1&post_type=tvshows&posts_per_page=2",
    "listing_genre": f"{API}/listing?page=1&post_type=movies&posts_per_page=2&genres=447",
    "search": f"{API}/search?query=odisea&post_type=movies,tvshows,animes",
    "single_movie": f"{API}/single?post_name=la-odisea-2026",
    "single_series": f"{API}/single?post_name=palacio-2026&post_type=tvshows",
    "single_anime": f"{API}/single?post_name=arcane-2021&post_type=animes",
    "episodes": f"{API}/episodes?post_id=77612",
    "player_movie": f"{API}/player?post_id=58978&_any=1",
    "player_episode": f"{API}/player?post_id=77614&_any=1",
    "sliders": f"{API}/sliders?type=movies&posts_per_page=3",
    "tops": f"{API}/tops?range=all&limit=3&post_type=movies,tvshows,animes",
}


def dump_fixtures(path: str = "AllCalidad/probe/fixtures.json") -> None:
    """Guarda respuestas reales para usarlas como fixtures de las pruebas unitarias."""
    collected: dict[str, object] = {}
    for name, url in FIXTURES.items():
        try:
            status, final_url, body = fetch(url)
            collected[name] = {"url": final_url, "status": status, "body": json.loads(body)}
        except Exception as error:  # noqa: BLE001
            collected[name] = {"url": url, "error": str(error)[:160]}
    home = fetch(ROOT + "/home/")[2]
    site_config = first_match(r"(window\.siteConfig\s*=\s*\{)", home)
    collected["site_config_present"] = bool(site_config)
    genres_block = first_match(r"genres:\{(.{0,3000}?)\},\s*years:", home)
    collected["genres_block"] = genres_block[:2400]
    pathlib_path = __import__("pathlib").Path(path)
    pathlib_path.write_text(json.dumps(collected, ensure_ascii=False, indent=1))
    notice({"kind": "fixtures", "path": path, "keys": sorted(collected.keys())})


def main() -> int:
    for path in (
        "/home/",
        "/peliculas/",
        "/peliculas/page/2/",
        "/series/",
        "/animes/",
        "/genero/accion/",
        "/genero/accion/page/2/",
        "/search/odisea/",
        "/tops/",
    ):
        try:
            card_probe(path)
        except Exception as error:  # noqa: BLE001
            notice({"kind": "page", "path": path, "exception": str(error)[:200]})

    for path in ("/peliculas/la-odisea-2026/", "/series/palacio-2026/"):
        try:
            detail_probe(path)
        except Exception as error:  # noqa: BLE001
            notice({"kind": "detail", "path": path, "exception": str(error)[:200]})

    for label, url in (
        ("listing-movies", f"{API}/listing?page=1&post_type=movies&posts_per_page=3"),
        ("listing-tvshows", f"{API}/listing?page=1&post_type=tvshows&posts_per_page=2"),
        ("listing-animes", f"{API}/listing?page=1&post_type=animes&posts_per_page=2"),
        ("listing-any", f"{API}/listing?page=1&posts_per_page=2"),
        ("sliders-movies", f"{API}/sliders?type=movies&posts_per_page=2"),
        ("sliders-tvshows", f"{API}/sliders?type=tvshows&posts_per_page=2"),
        ("sliders-animes", f"{API}/sliders?type=animes&posts_per_page=2"),
        ("tops-all", f"{API}/tops?range=all&limit=2&post_type=movies,tvshows,animes"),
        ("tops-week", f"{API}/tops?range=week&limit=2&post_type=movies"),
        ("search", f"{API}/search?query=odisea&post_type=movies,tvshows,animes"),
        ("search-page2", f"{API}/search?query=amor&post_type=movies,tvshows,animes&page=2"),
        ("search-size", f"{API}/search?query=amor&post_type=movies&posts_per_page=12"),
        ("single-movie", f"{API}/single?post_name=la-odisea-2026"),
        ("single-serie", f"{API}/single?post_name=palacio-2026"),
        ("episodes", f"{API}/episodes?post_id=77612"),
        ("player-movie", f"{API}/player?post_id=58978&_any=1"),
        ("player-episode", f"{API}/player?post_id=77614&_any=1"),
        ("player-anime", f"{API}/player?post_id=6789&_any=1"),
        ("listing-genre-a", f"{API}/listing?page=1&post_type=movies&posts_per_page=2&genre=447"),
        ("listing-genre-b", f"{API}/listing?page=1&post_type=movies&posts_per_page=2&genres=447"),
        ("listing-filter", f'{API}/listing?page=1&post_type=movies&posts_per_page=2&filter={quote(chr(123) + chr(34) + "genres" + chr(34) + ":[447]" + chr(125))}'),
        ("listing-orderby", f"{API}/listing?page=1&post_type=movies&posts_per_page=2&orderBy=rating&order=desc"),
        ("listing-latest", f"{API}/listing?page=1&post_type=movies,tvshows,animes&posts_per_page=2"),
        ("taxonomy-terms", f"{API}/terms?tax=genres"),
        ("episodes-season", f"{API}/episodes?post_id=77612&season=1"),
    ):
        try:
            api_probe(label, url)
        except Exception as error:  # noqa: BLE001
            notice({"kind": "api", "label": label, "exception": str(error)[:200]})

    site_config = fetch(ROOT + "/home/")[2]
    found = re.search(r"window\.siteConfig\s*=\s*\{", site_config)
    notice(
        {
            "kind": "site_config",
            "apiUrl": first_match(r"apiUrl:'([^']+)'", site_config),
            "fastApi": first_match(r"fastApi:'([^']+)'", site_config),
            "imageUrl": first_match(r"imageUrl:'([^']+)'", site_config),
            "embedsOrder": first_match(r"embedsOrder=\{([^}]*)\}", site_config)[:300],
            "config_present": bool(found),
            "genre_map_prefix": first_match(r"genres:\{(.{0,400})", site_config)[:400],
            "year_map_prefix": first_match(r"years:\{(.{0,240})", site_config)[:240],
            "quality_map_prefix": first_match(r"quality:\{(.{0,300})", site_config)[:300],
            "lang_map_prefix": first_match(r"lang:\{(.{0,300})", site_config)[:300],
            "cast_map_prefix": first_match(r"cast:\{(.{0,200})", site_config)[:200],
            "player_keys": first_match(r"player:\{([^}]{0,300})", site_config)[:300],
        }
    )

    player = json.loads(fetch(f"{API}/player?post_id=58978&_any=1")[2] or "{}")
    embeds = (player.get("data") or {}).get("embeds") or []
    for embed in embeds:
        url = embed.get("url") or ""
        host = urlsplit(url).hostname or ""
        try:
            if "vimeos" in host:
                vimeos_probe(url, ROOT + "/")
            elif "videoapp" in host:
                videoapp_probe(url, ROOT + "/")
        except Exception as error:  # noqa: BLE001
            notice({"kind": "embed", "host": host, "exception": str(error)[:200]})
    return 0




def round_two() -> None:
    """Segunda ronda: parámetros de filtrado, series largas y mapas de siteConfig."""
    api_probe("single-serie-type", f"{API}/single?post_name=palacio-2026&post_type=tvshows")
    api_probe("single-serie-plain", f"{API}/single?post_name=el-palacio-del-este-2026")
    api_probe("single-anime", f"{API}/single?post_name=arcane-2021")
    api_probe("episodes-anime", f"{API}/episodes?post_id=6789")
    api_probe("episodes-anime-season2", f"{API}/episodes?post_id=6789&season=2")
    api_probe("genres-multi", f"{API}/listing?page=1&post_type=movies&posts_per_page=2&genres=447,26")
    api_probe("genres-animes", f"{API}/listing?page=1&post_type=animes&posts_per_page=2&genres=51")
    api_probe("years-param", f"{API}/listing?page=1&post_type=movies&posts_per_page=2&years=78389")
    api_probe("year-param", f"{API}/listing?page=1&post_type=movies&posts_per_page=2&year=2026")
    api_probe("quality-param", f"{API}/listing?page=1&post_type=movies&posts_per_page=2&quality=61856")
    api_probe("lang-param", f"{API}/listing?page=1&post_type=movies&posts_per_page=2&lang=latino")
    api_probe("genres-and-search", f"{API}/search?query=guerra&post_type=movies&genres=26&posts_per_page=6")
    api_probe("tops-limit", f"{API}/tops?range=all&limit=20&post_type=animes")
    api_probe("wpf-episodes", f"{ROOT}/wp-json/wpf/v1/episodes?post_id=77612")

    long_series = fetch(f"{API}/search?query=chicago&post_type=tvshows")[2]
    try:
        parsed = json.loads(long_series)
        posts = ((parsed.get("data") or {}).get("posts") or [])
    except Exception:  # noqa: BLE001
        posts = []
    if posts:
        target = posts[0]
        notice({"kind": "long-series", "id": target.get("_id"), "title": target.get("title")})
        status, _, body = fetch(f"{API}/episodes?post_id={target.get('_id')}")
        try:
            payload = json.loads(body)
        except Exception:  # noqa: BLE001
            payload = {}
        data = payload.get("data") or []
        seasons = sorted({item.get("season_number") for item in data if isinstance(item, dict)})
        notice(
            {
                "kind": "long-series-episodes",
                "status": status,
                "count": len(data),
                "seasons": seasons[:20],
                "first": data[0] if data else None,
                "last": data[-1] if data else None,
                "has_pagination": "pagination" in (payload.get("data") if isinstance(payload.get("data"), dict) else {}),
            }
        )
        status2, _, body2 = fetch(f"{API}/episodes?post_id={target.get('_id')}&page=2")
        try:
            payload2 = json.loads(body2)
        except Exception:  # noqa: BLE001
            payload2 = {}
        notice(
            {
                "kind": "long-series-episodes-page2",
                "status": status2,
                "count": len(payload2.get("data") or []),
                "keys": sorted(payload2.keys()),
            }
        )

    home = fetch(ROOT + "/home/")[2]
    datas = first_match(r"datas:\{(.{0,60000})", home)
    if datas:
        for tax in ("genres", "quality", "lang", "years"):
            block = first_match(r'"?%s"?\s*:\s*\{' % tax, datas)
            start = re.search(r'"?%s"?\s*:\s*\{' % tax, datas)
            if not start:
                continue
            depth = 0
            fragment = ""
            for index in range(start.end() - 1, min(len(datas), start.end() + 40000)):
                char = datas[index]
                if char == "{":
                    depth += 1
                elif char == "}":
                    depth -= 1
                    if depth == 0:
                        fragment = datas[start.end() - 1 : index + 1]
                        break
            entries = re.findall(r'\\?"(\d+)\\?":\{\\?"name\\?":\\?"([^"\\]{1,60})', fragment)
            notice(
                {
                    "kind": "site_config_tax",
                    "tax": tax,
                    "size": len(fragment),
                    "count": len(entries),
                    "entries": entries[:140],
                }
            )
    notice(
        {
            "kind": "site_config_player",
            "servers": first_match(r"servers=\{([^}]*)\}", home)[:400],
            "reco": first_match(r"reco=\[([^\]]*)\]", home)[:200],
            "passwords": first_match(r"passwords=\{([^}]*)\}", home)[:200],
            "permalink_types": first_match(r"types:\{([^}]*)\}", home)[:400],
            "permalink_taxs": first_match(r"taxs:\{([^}]*)\}", home)[:500],
        }
    )

    iframe_match = re.search(r'<iframe[^>]+src="(https://vimeos\.net/[^"]+\?cf=[^"]+)"', fetch("https://videoapp.zip/e/movie/1368337", referer=ROOT + "/")[2])
    if iframe_match:
        vimeos_probe(iframe_match.group(1), "https://videoapp.zip/")


if __name__ == "__main__":
    code = main()
    round_two()
    dump_fixtures()
    sys.exit(code)
