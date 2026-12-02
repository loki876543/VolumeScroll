import re
import socket
from datetime import datetime, timedelta, timezone

socket.setdefaulttimeout(30)

HOURS_BACK = 12
HEADERS = {
    "User-Agent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64) Aggregator/1.0"
}


def is_fresh(published_at_str, hours=HOURS_BACK):
    """Проверяет, что дата (ISO 8601) не старше N часов."""
    if not published_at_str:
        return True
    try:
        dt = datetime.fromisoformat(published_at_str.replace("Z", "+00:00"))
        if dt.tzinfo is None:
            dt = dt.replace(tzinfo=timezone.utc)
        cutoff = datetime.now(timezone.utc) - timedelta(hours=hours)
        return dt >= cutoff
    except Exception:
        return True


def clean_text(text, max_len=200):
    """Обрезает текст и убирает лишние пробелы."""
    if not text:
        return ""
    text = re.sub(r"\s+", " ", text).strip()
    return text[:max_len] + ("…" if len(text) > max_len else "")
