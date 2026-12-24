#!/usr/bin/env python3
"""Process generated car sketch art into app assets.

Edge flood-fill background removal (bg is near-uniform dark), conservative
threshold so black tires/trim survive; alpha eroded 1px + feathered to kill
fringe. Crops to car bbox, emits phone (1200w) + wear (600w) WebP with
alpha, plus a Mustang launcher-icon foreground PNG.
"""
import os
from PIL import Image, ImageDraw, ImageFilter

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ART = os.path.join(ROOT, "art")
SOURCES = {
    "escape": "media-generation-accurate-side-profile-sketch-i-0-2aa84922-6069-44b7-a47c-e9bb3924f291.webp",
    "mustang": "media-generation-accurate-side-profile-sketch-i-0-ad9f5319-20bb-43c0-99e2-b08ba0399bfb.webp",
}
MARK = (255, 0, 255)


def cutout(path):
    img = Image.open(path).convert("RGB")
    w, h = img.size
    seeds = [(0, 0), (w - 1, 0), (0, h - 1), (w - 1, h - 1),
              (w // 2, 0), (w // 2, h - 1), (0, h // 2), (w - 1, h // 2),
              (w // 4, 0), (3 * w // 4, 0), (w // 4, h - 1), (3 * w // 4, h - 1)]
    for s in seeds:
        if img.getpixel(s) != MARK:
            ImageDraw.floodfill(img, s, MARK, thresh=18)
    # alpha: 0 where flood-filled
    px = img.load()
    alpha = Image.new("L", (w, h), 255)
    ap = alpha.load()
    removed = 0
    for y in range(h):
        for x in range(w):
            if px[x, y] == MARK:
                ap[x, y] = 0
                removed += 1
    # erode 1px (kill dark fringe) then feather
    alpha = alpha.filter(ImageFilter.MinFilter(3)).filter(ImageFilter.GaussianBlur(1.1))
    out = Image.open(path).convert("RGBA")
    out.putalpha(alpha)
    bbox = alpha.point(lambda a: 255 if a > 12 else 0).getbbox()
    m = int(0.012 * w)
    bbox = (max(0, bbox[0] - m), max(0, bbox[1] - m),
            min(w, bbox[2] + m), min(h, bbox[3] + m))
    out = out.crop(bbox)
    print(f"{os.path.basename(path)}: src {w}x{h} bg-removed {removed/(w*h):.1%} "
          f"crop {out.size[0]}x{out.size[1]}")
    return out


def save_webp(img, width, dest):
    h = round(img.size[1] * width / img.size[0])
    r = img.resize((width, h), Image.LANCZOS)
    os.makedirs(os.path.dirname(dest), exist_ok=True)
    r.save(dest, "WEBP", quality=80, method=6)
    print(f"  {os.path.relpath(dest, ROOT)} {width}x{h} {os.path.getsize(dest)//1024}KB")
    return r


def main():
    total = 0
    processed = {}
    for name, fn in SOURCES.items():
        img = cutout(os.path.join(ART, fn))
        processed[name] = img
        save_webp(img, 1200, os.path.join(
            ROOT, f"app/src/main/res/drawable-nodpi/car_{name}_art.webp"))
        save_webp(img, 600, os.path.join(
            ROOT, f"wear/src/main/res/drawable-nodpi/car_{name}_art.webp"))
    # Launcher foreground: red Mustang on transparent, bronze ring, safe-zone inset
    S = 432
    icon = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    d = ImageDraw.Draw(icon)
    d.ellipse([26, 26, S - 26, S - 26], outline=(201, 138, 76, 255), width=7)
    d.ellipse([40, 40, S - 40, S - 40], outline=(120, 80, 40, 160), width=2)
    car = processed["mustang"]
    cw = 348
    ch = round(car.size[1] * cw / car.size[0])
    car_r = car.resize((cw, ch), Image.LANCZOS)
    icon.alpha_composite(car_r, ((S - cw) // 2, (S - ch) // 2 + 6))
    dest = os.path.join(ROOT, "app/src/main/res/drawable-nodpi/ic_launcher_fg.png")
    icon.save(dest, optimize=True)
    print(f"  {os.path.relpath(dest, ROOT)} {S}x{S} {os.path.getsize(dest)//1024}KB")
    # preview sheet on dark + bronze widget-ish bg for eyeball check
    prev = Image.new("RGB", (1240, 760), (18, 18, 20))
    pd = ImageDraw.Draw(prev)
    y = 20
    for name in ("escape", "mustang"):
        img = processed[name]
        w = 1200
        h = round(img.size[1] * w / img.size[0])
        pd.rounded_rectangle([10, y - 6, 1230, y + h + 6], 28,
                             fill=(26, 24, 22), outline=(160, 110, 60), width=3)
        prev.paste(img.resize((w, h), Image.LANCZOS), (20, y),
                   img.resize((w, h), Image.LANCZOS))
        y += h + 26
    prev.save(os.path.join(ART, "processed-preview.png"))
    print("  art/processed-preview.png written")
    for base in ("app/src/main/res/drawable-nodpi", "wear/src/main/res/drawable-nodpi"):
        dpath = os.path.join(ROOT, base)
        for f in os.listdir(dpath):
            total += os.path.getsize(os.path.join(dpath, f))
    print(f"TOTAL art assets {total//1024}KB")


if __name__ == "__main__":
    main()
