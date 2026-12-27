"""Adds a color key to the rendered pictures in diagrams/png and diagrams/linkedin.

Run it after rendering:  python3 diagrams/add_key.py            all pictures
                         python3 diagrams/add_key.py 08 21      only these lessons

Needs Pillow (pip install pillow). Pictures are changed in place. A picture that gets a key
is marked inside the PNG file ("color-key"), and marked pictures are skipped, so running it
twice is safe. A fresh render has no mark and gets its key again. When you make new LinkedIn
pictures from diagrams/png, do that before you run this, or they would get two keys.
If a diagram changes, change its wording in KEYS too.
"""
import sys
from pathlib import Path
from PIL import Image, ImageDraw, ImageFont
from PIL.PngImagePlugin import PngInfo

HERE = Path(__file__).resolve().parent
MARK = "color-key"
LIFELINE = ("lifeline", "Time, top to bottom")
FLOW = [("box", "Step or result"), ("diamond", "Decision"), ("arrow", "Next step")]

# lesson -> list of (mark, meaning)
KEYS = {
    "01-scalability": [("box", "Client, router or app"), ("cylinder", "Shared store"), ("arrow", "Request or session data")],
    "02-load-balancing": [("box", "Client, balancer or server"), ("arrow", "Requests sent"), ("dotted", "Probe, or server skipped")],
    "03-caching": [("box", "App or cache"), ("cylinder", "Main data store"), ("arrow", "Read path (numbers = order)"), ("dotted", "Write path")],
    "04-cdn": [("actor", "Users or server"), LIFELINE, ("arrow", "Request"), ("dotted", "Reply"), ("note", "Note")],
    "05-consistent-hashing": [("box", "Key, ring position or node"), ("arrow", "From key to node")],
    "06-sharding": [("box", "Lookup step or shard"), ("arrow", "From key to shard"), ("dotted", "Buckets for a new shard")],
    "07-replication": [("actor", "Client or replica"), LIFELINE, ("arrow", "Request or log step"), ("dotted", "Reply")],
    "08-cap-pacelc": [("box", "Operation, replica or result"), ("arrow", "Goes to or leads to"), ("dotted", "Only in a partition")],
    "09-sql-vs-nosql": [("box", "Operation or stored data"), ("group", "Data model"), ("arrow", "Reads, joins or changes")],
    "10-indexing": [("box", "Operation, memtable or run"), ("arrow", "Write, read or merge path")],
    "11-rate-limiting": FLOW,
    "12-circuit-breaker": [("box", "Breaker state"), ("arrow", "Change of state")],
    "13-retries-backoff": FLOW,
    "14-idempotency": [("actor", "Client, store or operation"), LIFELINE, ("arrow", "Call"), ("dotted", "Reply"), ("frame", "Alternatives, one happens")],
    "15-message-queues": [("actor", "Program or queue"), LIFELINE, ("arrow", "Call or move"), ("dotted", "Reply or delete"), ("note", "Note"), ("frame", "Alternatives, one happens")],
    "16-pub-sub": [("box", "Producer, partition or group"), ("diamond", "Topic"), ("arrow", "Messages flow")],
    "17-saga": [("actor", "Orchestrator or service step"), LIFELINE, ("arrow", "Do or undo a step"), ("dotted", "Reply"), ("dotted-x", "Failure reply")],
    "18-consensus": [("actor", "Candidate or voting node"), LIFELINE, ("arrow", "Message or own step"), ("dotted", "Vote reply"), ("note", "Note")],
    "19-api-gateway-discovery": [("box", "Client, service or error code"), ("diamond", "Gateway"), ("arrow", "Request path"), ("dotted", "Heartbeat")],
    "20-bloom-filter": FLOW,
    "21-unique-ids": FLOW,
    "22-distributed-locks": [("actor", "Client, lock or resource"), LIFELINE, ("arrow", "Request"), ("dotted", "Reply"), ("note", "Note")],
    "23-observability": [("box", "Request, trace, log or metric"), ("arrow", "Data flow")],
    "24-search-inverted-index": [("box", "Data or processing step"), ("arrow", "Data flow")],
    "25-realtime-websockets": [("actor", "User or server"), LIFELINE, ("arrow", "Message sent"), ("dotted", "Push to the user")],
    "26-outbox-cdc": [("actor", "Service, database or broker"), LIFELINE, ("arrow", "Call, event or own step")],
    "27-cqrs-event-sourcing": [("box", "Step, request or error"), ("diamond", "Decision"), ("cylinder", "Data store"), ("arrow", "Next step or data")],
    "28-blob-storage-uploads": [("actor", "Client, server or store"), LIFELINE, ("arrow", "Request"), ("dotted", "Reply"), ("note", "Note")],
    "29-geospatial": FLOW,
    "30-capstone-url-shortener": [("box", "Client, service or response"), ("diamond", "Rate limit or cache check"), ("cylinder", "Database or queue"), ("arrow", "Request or data path")],
}
# text height in diagrams/png where the picture itself was rendered smaller than 32 px
TEXT = {"10-indexing": 27, "24-search-inverted-index": 26, "26-outbox-cdc": 30, "27-cqrs-event-sourcing": 23, "30-capstone-url-shortener": 26}

VIOLET, BORDER, LINE = "#ececff", "#9370db", "#333333"   # Mermaid's default theme
NOTE, GROUP, YELLOW = "#fff5ad", "#ffffde", "#aaaa33"
SS = 4  # draw 4 times larger, then shrink: smooth edges


def font(px, bold=False):
    for name in (("LiberationSans-Bold.ttf", "Arial Bold.ttf", "arialbd.ttf", "DejaVuSans-Bold.ttf") if bold
                 else ("LiberationSans-Regular.ttf", "Arial.ttf", "arial.ttf", "DejaVuSans.ttf")):
        try:
            return ImageFont.truetype(name, px)
        except OSError:
            pass
    return ImageFont.load_default(px)


def mark_width(kind):
    return {"lifeline": 0.5, "arrow": 2.2, "dotted": 2.2, "dotted-x": 2.2, "diamond": 1.4}.get(kind, 1.5)


def draw_mark(d, kind, x, y, u):
    """Draws one sample, left edge x, middle y; u is the text height, everything in big pixels."""
    w, h = mark_width(kind) * u, 0.5 * u
    t = max(SS, round(u * 0.06))
    if kind in ("box", "note", "group"):
        fill, edge = {"box": (VIOLET, BORDER), "note": (NOTE, YELLOW), "group": (GROUP, YELLOW)}[kind]
        d.rectangle((x, y - h, x + w, y + h), fill=fill, outline=edge, width=t)
    elif kind == "actor":
        d.rounded_rectangle((x, y - h, x + w, y + h), radius=0.12 * u, fill=VIOLET, outline=BORDER, width=t)
    elif kind == "diamond":
        h, m = 0.62 * u, x + w / 2
        pts = [(x, y), (m, y - h), (x + w, y), (m, y + h)]
        d.polygon(pts, fill=VIOLET)
        d.line(pts + pts[:2], fill=BORDER, width=t, joint="curve")
    elif kind == "cylinder":
        h, e = 0.6 * u, 0.2 * u
        d.ellipse((x, y + h - 2 * e, x + w, y + h), fill=VIOLET, outline=BORDER, width=t)
        d.rectangle((x, y - h + e, x + w, y + h - e), fill=VIOLET)
        for side in (x, x + w - t):
            d.rectangle((side, y - h + e, side + t - 1, y + h - e), fill=BORDER)
        d.ellipse((x, y - h, x + w, y - h + 2 * e), fill=VIOLET, outline=BORDER, width=t)
    elif kind == "lifeline":
        d.line((x + w / 2, y - 0.6 * u, x + w / 2, y + 0.6 * u), fill=BORDER, width=round(1.3 * t))
    elif kind == "frame":
        step = 0.2 * u
        for a, b, vertical in ((x, x + w, False), (y - h, y + h, True)):
            n = round((b - a) / step) // 2 * 2 + 1
            for i in range(0, n, 2):
                p, q = a + (b - a) * i / n, a + (b - a) * (i + 1) / n
                for side in ((x, x + w) if vertical else (y - h, y + h)):
                    d.line((side, p, side, q) if vertical else (p, side, q, side), fill=BORDER, width=t)
    else:  # arrows
        tip, head = x + w, 0.5 * u
        if kind == "arrow":
            d.line((x, y, tip - head, y), fill=LINE, width=t)
        else:
            p, step = x, 0.14 * u
            end = tip - (head if kind == "dotted" else step)
            while p < end:
                d.line((p, y, min(p + step, end), y), fill=LINE, width=t)
                p += 2 * step
        if kind == "dotted-x":
            r, c = 0.2 * u, tip - 0.2 * u
            d.line((c - r, y - r, c + r, y + r), fill=LINE, width=round(1.5 * t))
            d.line((c - r, y + r, c + r, y - r), fill=LINE, width=round(1.5 * t))
        else:
            d.polygon([(tip, y), (tip - head, y - head / 2), (tip - head, y + head / 2)], fill=LINE)


def layout(items, px, width):
    """Splits the entries into rows. Returns (rows, x of the first entry, widest row)."""
    f, first = font(px * SS), font(px * SS, True).getlength("Color key") / SS + 1.1 * px
    rows, x, widest = [[]], first, 0
    for kind, text in items:
        w = (mark_width(kind) + 0.4) * px + f.getlength(text) / SS
        if rows[-1] and x + w > width:
            rows.append([])
            x = first
        rows[-1].append((x, kind, text))
        widest = max(widest, x + w)
        x += w + 1.1 * px
    return rows, first, widest


def strip(rows, px, size, x0, y0, row_height, bg):
    """A picture of the given size with the key in it; y0 is the middle of the first row."""
    im = Image.new("RGB", (size[0] * SS, size[1] * SS), bg)
    d, f = ImageDraw.Draw(im), font(px * SS)
    d.text((x0 * SS, (y0 + 0.36 * px) * SS), "Color key", font=font(px * SS, True), fill=LINE, anchor="ls")
    for n, row in enumerate(rows):
        y = (y0 + n * row_height) * SS
        for x, kind, text in row:
            draw_mark(d, kind, (x0 + x) * SS, y, px * SS)
            d.text(((x0 + x + (mark_width(kind) + 0.4) * px) * SS, y + 0.36 * px * SS), text, font=f, fill=LINE, anchor="ls")
    return im.resize(size, Image.LANCZOS)


def key_png(im, name):
    """Adds the key in a strip below the picture."""
    px = TEXT.get(name, 32)
    margin, row_height = round(0.75 * px), round(1.75 * px)
    rows, _, widest = layout(KEYS[name], px, im.width - 2 * margin)
    if widest > im.width - 2 * margin:
        raise SystemExit("%s: a key entry is wider than the picture, shorten it" % name)
    top = round(1.6 * px)
    height = top + row_height * (len(rows) - 1) + round(1.1 * px)
    out = Image.new("RGB", (im.width, im.height + height), "white")
    out.paste(im, (0, 0))
    out.paste(strip(rows, px, (im.width, height), margin, top, row_height, "white"), (0, im.height))
    ImageDraw.Draw(out).line((margin, im.height + 6, im.width - margin, im.height + 6), fill="#d8d8e4", width=2)
    return out


def key_linkedin(im, name):
    """Adds the key in the free band between the white chart panel and the footer; the size stays 1200x627."""
    bg, left, right = im.getpixel((5, im.height - 5)), 40, im.width - 40
    middle = im.width // 2
    panel = max(y for y in range(100, 580) if im.getpixel((middle, y)) != bg)  # last row of the chart panel
    foot = next(y for y in range(panel + 2, im.height)
                if any(im.getpixel((x, y)) != bg for x in range(left, right)))  # first row of the footer text
    tight = foot - panel < 42
    px = 14 if tight else 16
    while px > 11 and len(layout(KEYS[name], px, right - left)[0]) > 1:
        px -= 1
    rows, _, widest = layout(KEYS[name], px, right - left)
    if len(rows) > 1 or foot - panel < 1.7 * px:
        raise SystemExit("%s: no room for the key" % name)
    height = min(foot - panel - 1, 48)
    x0 = max(left, round((im.width - widest) / 2))
    out = im.copy()
    out.paste(strip(rows, px, (im.width, height), x0, height / 2 - (2 if tight else 0), 0, bg), (0, panel + 1))
    return out


def main(only):
    for folder, add in (("png", key_png), ("linkedin", key_linkedin)):
        for path in sorted((HERE / folder).glob("*.png")):
            name = path.stem
            if only and not any(name.startswith(o) for o in only):
                continue
            if name not in KEYS:
                print("no wording in KEYS:", folder, name)
                continue
            with Image.open(path) as im:
                if MARK in im.info:
                    print("has a key already:", folder, name)
                    continue
                out = add(im.convert("RGB"), name)
            info = PngInfo()
            info.add_text(MARK, "added by diagrams/add_key.py")
            out.save(path, optimize=True, pnginfo=info)
            print("key added:", folder, name, "%dx%d" % out.size)


if __name__ == "__main__":
    main(sys.argv[1:])
