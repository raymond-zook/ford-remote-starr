#!/usr/bin/env python3
"""Raymond's black silhouette line-art -> transparent ice-white
shortcut icons. Prefers art/car-silhouettes.zip (separate Mustang /
Escape images) over cropping art/shortcut-source.jpg (top=Mustang,
bottom=Escape, white background).

Dark pixels become ice-white (#DFF3FD) with alpha from darkness, so
white detail lines become transparent and show the dark shortcut disc
through them. Writes app/src/main/res/drawable-nodpi/
shortcut_{mustang,escape}.png + base64 copies in art/base64/."""
import base64
import io
import os
import zipfile
from PIL import Image, ImageDraw

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, "art", "shortcut-source.jpg")
ZIP = os.path.join(ROOT, "art", "car-silhouettes.zip")
ICE = (0xDF, 0xF3, 0xFD)
IMG_EXT = (".png", ".jpg", ".jpeg", ".webp")


def split_halves(img):
    g = img.convert("L")
    w, h = g.size
    px = g.load()
    best_y, best = h // 2, -1.0
    for y in range(h // 3, 2 * h // 3):
        white = sum(1 for x in range(0, w, 4) if px[x, y] > 240)
        if white > best:
            best, best_y = white, y
    return img.crop((0, 0, w, best_y)), img.crop((0, best_y, w, h))


def from_zip():
    """Return (mustang_img, escape_img) or None; prints zip contents."""
    if not os.path.exists(ZIP):
        return None
    try:
        z = zipfile.ZipFile(ZIP)
    except Exception as e:
        print(f"shortcut zip unreadable ({e}); falling back to JPG")
        return None
    names = [n for n in z.namelist() if not n.endswith("/")]
    print("shortcut zip contents:", ", ".join(names) or "(empty)")
    imgs = []
    for n in names:
        if os.path.splitext(n)[1].lower() in IMG_EXT and "__MACOSX" not in n:
            try:
                imgs.append((n, Image.open(io.BytesIO(z.read(n))).copy()))
            except Exception as e:
                print(f"  skip {n}: {e}")
    if len(imgs) < 2:
        print("shortcut zip has <2 usable images; falling back to JPG")
        return None
    mustang = next((i for n, i in imgs if "mustang" in n.lower()), None)
    escape = next((i for n, i in imgs if "escape" in n.lower()), None)
    if mustang is None or escape is None or mustang is escape:
        # Unnamed: Mustang front 3/4 is wider/shorter than Escape.
        ranked = sorted(imgs, key=lambda t: t[1].width / max(1, t[1].height),
                        reverse=True)
        mustang, escape = ranked[0][1], ranked[1][1]
        print(f"shortcut zip unnamed; by aspect: mustang={ranked[0][0]} "
              f"escape={ranked[1][0]}")
    return mustang, escape


def to_icon(img, blank_corner=False):
    rgba = img.convert("RGBA")
    g = rgba.convert("L")
    if blank_corner:
        # Blank screenshot picture-in-picture thumbnail (top-right).
        ImageDraw.Draw(g).rectangle(
            [int(g.width * 0.85), 0, g.width, int(g.height * 0.20)], fill=255)
        ImageDraw.Draw(rgba).rectangle(
            [int(g.width * 0.85), 0, g.width, int(g.height * 0.20)],
            fill=(255, 255, 255, 0))
    # Trim border: content = dark or (for transparent PNGs) opaque-dark.
    src_alpha = rgba.getchannel("A")
    mask = Image.new("L", g.size, 0)
    mp, gp, ap = mask.load(), g.load(), src_alpha.load()
    for y in range(g.height):
        for x in range(g.width):
            if gp[x, y] < 200 and ap[x, y] > 16:
                mp[x, y] = 255
    bbox = mask.getbbox()
    if bbox:
        pad = 12
        bbox = (max(0, bbox[0] - pad), max(0, bbox[1] - pad),
                min(g.width, bbox[2] + pad), min(g.height, bbox[3] + pad))
        g = g.crop(bbox)
        src_alpha = src_alpha.crop(bbox)
    out = Image.new("RGBA", g.size, ICE + (0,))
    dark_alpha = g.point(lambda v: max(0, min(255, int((235 - v) * 255 / 235))))
    # Multiply by source alpha (transparent PNGs keep their cutout).
    alpha = Image.composite(dark_alpha, Image.new("L", g.size, 0),
                            src_alpha.point(lambda a: a))
    # composite with mask=src_alpha blends; rescale properly per-pixel:
    apx, dpx = src_alpha.load(), dark_alpha.load()
    alpha = Image.new("L", g.size)
    opx = alpha.load()
    for y in range(g.height):
        for x in range(g.width):
            opx[x, y] = dpx[x, y] * apx[x, y] // 255
    out.putalpha(alpha)
    out.thumbnail((512, 512), Image.LANCZOS)
    return out


def to_tile_icon(icon):
    """QS tile icon: pure-white alpha mask of the silhouette on a
    square canvas (system tints it). New resource names tile_*_v31
    bust Samsung's cached tile icon from earlier versions."""
    alpha = icon.getchannel("A")
    side = 192
    out = Image.new("RGBA", (side, side), (255, 255, 255, 0))
    w = int(side * 0.94)
    h = max(1, int(w * icon.height / icon.width))
    if h > side:
        h = side
        w = max(1, int(h * icon.width / icon.height))
    mask = alpha.resize((w, h), Image.LANCZOS)
    white = Image.new("RGBA", (w, h), (255, 255, 255, 255))
    white.putalpha(mask)
    out.alpha_composite(white, ((side - w) // 2, (side - h) // 2))
    return out


def save(name, icon, wear=False):
    rels = [f"app/src/main/res/drawable-nodpi/{name}.png"]
    if wear:
        # v3.9: Wear uses the same silhouette art as the phone.
        rels.append(f"wear/src/main/res/drawable-nodpi/{name}.png")
    for rel in rels:
        dest = os.path.join(ROOT, rel)
        os.makedirs(os.path.dirname(dest), exist_ok=True)
        icon.save(dest, optimize=True)
        b64 = os.path.join(ROOT, "art", "base64", rel.replace("/", "__") + ".b64")
        os.makedirs(os.path.dirname(b64), exist_ok=True)
        with open(dest, "rb") as f, open(b64, "wb") as o:
            o.write(base64.encodebytes(f.read()))
        print(f"{rel} {icon.size[0]}x{icon.size[1]}")


def main():
    pair = from_zip()
    if pair:
        mustang, escape = pair
        m_icon, e_icon = to_icon(mustang), to_icon(escape)
        print("shortcut icons: from zip")
    else:
        top, bottom = split_halves(Image.open(SRC))
        m_icon, e_icon = to_icon(top, blank_corner=True), to_icon(bottom)
        print("shortcut icons: from JPG crop")
    save("shortcut_mustang", m_icon, wear=True)
    save("shortcut_escape", e_icon, wear=True)
    save("tile_mustang_v31", to_tile_icon(m_icon))
    save("tile_escape_v31", to_tile_icon(e_icon))


if __name__ == "__main__":
    main()
