import csv
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont

RESULTS = Path(__file__).resolve().parent / "results"


def chart(rows, metric, title, axis, filename, places):
    image = Image.new("RGB", (860, 500), "white")
    draw = ImageDraw.Draw(image)
    title_font = ImageFont.truetype("segoeui.ttf", 29)
    label_font = ImageFont.truetype("segoeui.ttf", 17)
    ink, blue = "#24354a", "#276b9b"
    left, top, right, bottom = 94, 96, 814, 418
    values = [float(row[metric]) for row in rows]
    if metric == "fitness_mean":
        low = max(0, min(values) - 0.01)
        high = min(1, max(values) + 0.01)
    else:
        low, high = 0, max(values) * 1.15

    draw.text((left, 30), title, fill=ink, font=title_font)
    draw.text((left, 70), axis, fill=ink, font=label_font)
    for tick in range(6):
        y = bottom - (bottom - top) * tick / 5
        draw.line((left, y, right, y), fill="#d7e0e8", width=1)
        draw.text((left - 10, y), f"{low + (high - low) * tick / 5:.{places}f}",
                  anchor="rm", fill=ink, font=label_font)

    points = []
    for i, (row, value) in enumerate(zip(rows, values)):
        x = left + (right - left) * (i + 0.5) / len(rows)
        y = bottom - (bottom - top) * (value - low) / (high - low)
        points.append((x, y))
        draw.text((x, bottom + 15), row["variant"], anchor="mt", fill=ink, font=label_font)
        draw.text((x, y - 11), f"{value:.{places}f}", anchor="mb", fill=blue, font=label_font)
    draw.text((right, 478), "Шаг по горизонтали — удвоение", anchor="rb", fill=ink, font=label_font)
    draw.line(points, fill=blue, width=3)
    for x, y in points:
        draw.ellipse((x - 4, y - 4, x + 4, y + 4), fill=blue)
    image.save(RESULTS / filename)


with (RESULTS / "summary.csv").open() as file:
    measurements = list(csv.DictReader(file))

for experiment, metric, title, axis, filename, places in [
    ("branches", "seconds_median", "Время и число ветвей", "Медиана, с", "time-branches.png", 2),
    ("branches", "fitness_mean", "Качество и число ветвей", "Средний fitness", "fitness-branches.png", 3),
    ("population", "seconds_median", "Время и размер популяции", "Медиана, с", "time-population.png", 2),
]:
    chart([row for row in measurements if row["experiment"] == experiment],
          metric, title, axis, filename, places)
