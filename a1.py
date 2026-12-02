import re
from datetime import datetime, timedelta, timezone

import requests
from bs4 import BeautifulSoup

from common import HEADERS, clean_text  # noqa: F401

TUTU_ROUTES = [
    # (st1, st2, "Название маршрута")
    (30404, 28904, "Икша"),
    (20000, 30404, "Савел-Икша"),
    (28704, 30404, "Т-Икша"),
    (28904, 30404, "Д-Икша"),
]

WEATHER_CODES = {
    0: "ясно", 1: "преимущественно ясно", 2: "переменная облачность", 3: "пасмурно",
    45: "туман", 48: "изморозь",
    51: "слабая морось", 53: "морось", 55: "сильная морось",
    56: "слабая ледяная морось", 57: "ледяная морось",
    61: "слабый дождь", 63: "дождь", 65: "сильный дождь",
    66: "слабый ледяной дождь", 67: "ледяной дождь",
    71: "слабый снег", 73: "снег", 75: "сильный снег", 77: "снежная крупа",
    80: "слабые ливни", 81: "ливни", 82: "сильные ливни",
    85: "слабый снегопад", 86: "сильный снегопад",
    95: "гроза", 96: "гроза с градом", 99: "сильная гроза с градом",
}

NEWS_MARKER = "📰 Новости за последние 12 часов"


def fetch_weather():
    url = "https://api.open-meteo.com/v1/forecast"
    params = {
        "latitude": 55.7558,
        "longitude": 37.6173,
        "daily": (
            "temperature_2m_max,temperature_2m_min,"
            "precipitation_sum,precipitation_probability_max,"
            "weather_code,wind_speed_10m_max"
        ),
        "forecast_days": 2,
        "timezone": "Europe/Moscow",
    }
    try:
        r = requests.get(url, params=params, headers=HEADERS, timeout=20)
        r.raise_for_status()
        d = r.json().get("daily", {})
        dates = d.get("time", [])
        tmax = d.get("temperature_2m_max", [])
        tmin = d.get("temperature_2m_min", [])
        precip = d.get("precipitation_sum", [])
        prob = d.get("precipitation_probability_max", [])
        codes = d.get("weather_code", [])
        wind = d.get("wind_speed_10m_max", [])

        lines = []
        for i, date in enumerate(dates):
            desc = WEATHER_CODES.get(codes[i], f"код {codes[i]}")
            wind_val = wind[i]
            wind_str = f"{wind_val} м/с"
            if wind_val is not None and wind_val > 5:
                wind_str += " ⚠️"
            lines.append(
                f"  {date}: {tmin[i]}…{tmax[i]}°C, {desc}, "
                f"осадки {precip[i]} мм ({prob[i]}%), ветер {wind_str}"
            )
        return "\n".join(lines) if lines else "  Нет данных."
    except Exception as e:
        return f"  Ошибка получения погоды: {e}"


def fetch_tutu_route(st1, st2, name):
    url = f"https://www.tutu.ru/rasp.php?st1={st1}&st2={st2}"
    try:
        r = requests.get(url, headers=HEADERS, timeout=30)
        r.raise_for_status()
        soup = BeautifulSoup(r.text, "lxml")

        time_pattern = re.compile(r"\b([01]?\d|2[0-3]):[0-5]\d\b")
        departures = []

        for element in soup.find_all(string=time_pattern):
            text = element.strip()
            match = re.match(r"^([01]?\d|2[0-3]):[0-5]\d", text)
            if match:
                departures.append(match.group(0))

        unique_departures = list(dict.fromkeys(departures))

        if not unique_departures:
            return f"Маршрут: {name}\n  Не удалось извлечь время отправления"

        return (
            f"Маршрут: {name}"
            f"   {', '.join(unique_departures[:15])}"
        )
    except Exception as e:
        return f"Маршрут: {name}  Ошибка: {e}"


def fetch_tutu():
    output = []
    for st1, st2, name in TUTU_ROUTES:
        output.append(fetch_tutu_route(st1, st2, name))
    return output


def read_news_section(path="report.txt"):
    try:
        with open(path, "r", encoding="utf-8") as f:
            content = f.read()
    except FileNotFoundError:
        return ""
    idx = content.find(NEWS_MARKER)
    if idx == -1:
        # Preserve old-format news blocks (🔹 sections) if present
        idx = content.find("\n🔹 ")
        if idx == -1:
            return ""
        return "\n" + NEWS_MARKER + "\n" + "-" * 30 + content[idx:]
    return "\n" + content[idx:].rstrip() + "\n"


def build_report():
    lines = []
    now = datetime.now(timezone(timedelta(hours=3))).strftime("%Y-%m-%d %H:%M")
    lines.append(f"📅 Отчёт на {now}")
    lines.append(fetch_weather())
    lines.append("")
    lines.append("-" * 30)
    tutu_lines = fetch_tutu()
    lines.extend(tutu_lines if tutu_lines else ["  Нет данных."])

    report = "\n".join(lines).rstrip() + "\n"
    news = read_news_section()
    if news:
        report += news
    return report


if __name__ == "__main__":
    report = build_report()
    print(report)
    with open("report.txt", "w", encoding="utf-8") as f:
        f.write(report)
    print(f"\n✅ Сохранено в report.txt")
