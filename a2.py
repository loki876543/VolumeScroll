from datetime import datetime, timedelta, timezone

import feedparser
import requests
from bs4 import BeautifulSoup

from common import HEADERS, clean_text, is_fresh

NEWS_MARKER = "📰 Новости за последние 12 часов"


def fetch_lenta():
    feed_url = "https://lenta.ru/rss/news"
    try:
        feed = feedparser.parse(feed_url)
        items = []
        for entry in feed.entries:
            published = entry.get("published", "")
            iso = ""
            if published:
                try:
                    dt = datetime(*published[:6], tzinfo=timezone.utc)
                    iso = dt.isoformat()
                except Exception:
                    iso = ""
            if is_fresh(iso):
                items.append({
                    "source": "Lenta.ru",
                    "title": clean_text(entry.get("title", "")),
                })
        return items
    except Exception as e:
        return [{"source": "Lenta.ru", "error": str(e)}]


def fetch_blogbankir():
    url = "https://blogbankir.ru/"
    try:
        r = requests.get(url, headers=HEADERS, timeout=30)
        r.raise_for_status()
        soup = BeautifulSoup(r.text, "lxml")
        posts = []
        for article in soup.select("article"):
            time_tag = article.select_one("time[datetime]")
            iso_date = time_tag.get("datetime", "") if time_tag else ""
            if not is_fresh(iso_date):
                continue

            share_btn = article.select_one(".post-share-btn")
            title = ""
            post_url = ""
            if share_btn:
                title = share_btn.get("data-title", "").strip()
                post_url = share_btn.get("data-url", "").strip()
            if not title:
                link = article.select_one("a[href*='/post/']")
                if link:
                    title = link.get_text(" ", strip=True)
                    href = link.get("href", "")
                    post_url = href if href.startswith("http") else f"https://blogbankir.ru{href}"
            if not title:
                continue

            body = article.select_one(".post-body, .post-content, .article-content")
            text = body.get_text(" ", strip=True) if body else article.get_text(" ", strip=True)
            text = clean_text(text, max_len=2000)
            posts.append({
                "source": "Blogbankir",
                "title": clean_text(title, max_len=300),
                "text": text,
            })
        return posts
    except Exception as e:
        return [{"source": "Blogbankir", "error": str(e)}]


def fetch_gazeta():
    feed_url = "https://www.gazeta.ru/export/rss/first.xml"
    try:
        feed = feedparser.parse(feed_url)
        items = []
        for entry in feed.entries:
            published = entry.get("published_parsed")
            iso = ""
            if published:
                try:
                    dt = datetime(*published[:6], tzinfo=timezone.utc)
                    iso = dt.isoformat()
                except Exception:
                    iso = ""
            if is_fresh(iso):
                items.append({
                    "source": "Gazeta.ru",
                    "title": clean_text(entry.get("title", "")),
                })
        return items
    except Exception as e:
        return [{"source": "Gazeta.ru", "error": str(e)}]


def fetch_strana():
    url = "https://t.me/s/stranaua"
    try:
        r = requests.get(url, headers=HEADERS, timeout=30)
        r.raise_for_status()
        soup = BeautifulSoup(r.text, "lxml")
        posts = []
        for msg in soup.select(".tgme_widget_message"):
            text_div = msg.select_one(".tgme_widget_message_text")
            if not text_div:
                continue
            text = text_div.get_text(" ", strip=True)
            time_tag = msg.select_one("time")
            iso_date = time_tag.get("datetime") if time_tag else ""
            if is_fresh(iso_date):
                posts.append({
                    "source": "Strana.news (TG)",
                    "title": clean_text(text, max_len=200),
                })
        return posts
    except Exception as e:
        return [{"source": "Strana.news (TG)", "error": str(e)}]


def build_news_section():
    all_news = []
    all_news.extend(fetch_lenta())
    all_news.extend(fetch_gazeta())
    all_news.extend(fetch_strana())
    all_news.extend(fetch_blogbankir())

    sources = {}
    for item in all_news:
        src = item.get("source", "Unknown")
        sources.setdefault(src, []).append(item)

    lines = [NEWS_MARKER, "-" * 30]
    for src, items in sources.items():
        lines.append(f"\n🔹 {src}")
        if items and "error" in items[0]:
            lines.append(f"  ❌ {items[0]['error']}")
            continue
        if not items:
            lines.append("  Нет свежих материалов.")
            continue
        for it in items[:10]:
            lines.append(f"  • {it['title']}")
            if it.get("text") and it["text"] != it["title"]:
                lines.append(f"    {it['text']}")
            if it.get("url"):
                lines.append(f"    {it['url']}")
    lines.append("")
    return "\n".join(lines)


def replace_news_section(report_text, news_section):
    idx = report_text.find(NEWS_MARKER)
    if idx == -1:
        idx = report_text.find("\n🔹 ")
        if idx == -1:
            base = report_text.rstrip()
            sep = "\n\n" if base else ""
            return base + sep + news_section + "\n"
    base = report_text[:idx].rstrip()
    return base + "\n\n" + news_section + "\n"


def build_report():
    try:
        with open("report.txt", "r", encoding="utf-8") as f:
            existing = f.read()
    except FileNotFoundError:
        now = datetime.now(timezone(timedelta(hours=3))).strftime("%Y-%m-%d %H:%M")
        existing = f"📅 Отчёт на {now}\n\n"

    news_section = build_news_section()
    return replace_news_section(existing, news_section)


if __name__ == "__main__":
    report = build_report()
    print(report)
    with open("report.txt", "w", encoding="utf-8") as f:
        f.write(report)
    print(f"\n✅ Сохранено в report.txt")
