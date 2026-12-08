"""Illustrative (not to scale) map of central Bengaluru, drawn from scratch."""
from PIL import Image, ImageDraw, ImageFont, ImageFilter
import math
F = "/usr/share/fonts/truetype/inter/Inter-SemiBold.ttf"
def font(sz, bold=False):
    import glob
    c = glob.glob("/usr/share/fonts/opentype/inter/Inter-%s.otf" % ("Bold" if bold else "Medium")) or glob.glob("/usr/share/fonts/**/DejaVuSans.ttf", recursive=True)
    return ImageFont.truetype(c[0], sz)

def draw_map(W, H, s=1.0):
    """W,H pixels; s = label scale."""
    im = Image.new("RGB", (W, H), (242, 239, 233))
    d = ImageDraw.Draw(im)
    P = lambda x, y: (x * W, y * H)
    # neighbourhood blocks (subtle)
    import random; r = random.Random(4)
    for _ in range(int(W * H / 2600)):
        x, y = r.random() * W, r.random() * H; w, h = r.uniform(14, 40) * s, r.uniform(10, 30) * s
        d.rectangle([x, y, x + w, y + h], fill=(234, 230, 223))
    # parks
    def blob(cx, cy, rx, ry, fill, rot=0):
        pts = [(cx * W + rx * W * math.cos(t) * (1 + 0.12 * math.sin(3 * t + rot)), cy * H + ry * H * math.sin(t) * (1 + 0.1 * math.cos(2 * t + rot))) for t in [i * math.pi / 30 for i in range(60)]]
        d.polygon(pts, fill=fill)
    green, water = (200, 226, 190), (170, 211, 236)
    blob(0.50, 0.40, 0.065, 0.085, green)            # Cubbon Park
    blob(0.45, 0.70, 0.05, 0.065, green, 1)           # Lalbagh
    blob(0.30, 0.20, 0.03, 0.04, green, 2)            # Sankey area green
    blob(0.80, 0.55, 0.035, 0.03, green, 3)
    blob(0.63, 0.33, 0.035, 0.04, water)              # Ulsoor Lake
    blob(0.34, 0.17, 0.022, 0.028, water, 1)          # Sankey Tank
    blob(0.55, 0.06, 0.06, 0.045, water, 2)           # Hebbal Lake
    blob(0.85, 0.88, 0.09, 0.05, water, 3)            # Bellandur Lake
    blob(0.18, 0.88, 0.03, 0.03, water, 4)
    # roads: (points, width)
    def road(pts, w, col=(255, 255, 255), edge=(214, 208, 198)):
        pts = [P(*p) for p in pts]
        d.line(pts, fill=edge, width=int(w * s + 3), joint="curve")
        d.line(pts, fill=col, width=int(w * s), joint="curve")
    major = (255, 236, 179); medge = (230, 196, 120)
    ring = [(0.5 + 0.43 * math.cos(t), 0.5 + 0.44 * math.sin(t)) for t in [i * math.pi / 40 for i in range(81)]]
    road(ring, 9, major, medge)                       # Outer Ring Road
    road([(0.50, 0.0), (0.52, 0.18), (0.50, 0.33)], 9, major, medge)    # Bellary Rd
    road([(0.0, 0.18), (0.25, 0.27), (0.42, 0.36)], 8, major, medge)    # Tumkur Rd
    road([(0.0, 0.78), (0.25, 0.62), (0.43, 0.52)], 8, major, medge)    # Mysore Rd
    road([(0.52, 0.55), (0.66, 0.72), (0.78, 1.0)], 9, major, medge)    # Hosur Rd
    road([(0.56, 0.42), (0.75, 0.38), (1.0, 0.33)], 8, major, medge)    # Old Madras Rd
    road([(0.40, 0.45), (0.50, 0.465), (0.62, 0.43), (0.72, 0.47), (1.0, 0.52)], 7)  # MG Rd / Old Airport Rd
    road([(0.40, 0.30), (0.40, 0.62), (0.38, 0.85)], 6)
    road([(0.30, 0.40), (0.60, 0.60), (0.70, 0.62)], 5)
    road([(0.62, 0.58), (0.62, 0.80)], 5); road([(0.20, 0.45), (0.40, 0.45)], 5)
    road([(0.68, 0.20), (0.62, 0.43)], 5); road([(0.30, 0.55), (0.48, 0.80), (0.48, 1.0)], 5)
    for i in range(14):   # minor streets
        x = 0.07 * i; road([(x, 0), (x + 0.05, 1)], 2)
        y = 0.075 * i; road([(0, y), (1, y + 0.03)], 2)
    # metro lines
    d.line([P(0.08, 0.44), P(0.40, 0.45), P(0.50, 0.465), P(0.62, 0.43), P(0.95, 0.40)], fill=(128, 72, 160), width=int(4 * s))
    d.line([P(0.35, 0.05), P(0.40, 0.30), P(0.42, 0.55), P(0.40, 0.95)], fill=(40, 150, 80), width=int(4 * s))
    # labels
    def label(t, x, y, sz=13, col=(90, 90, 90), bold=False):
        f = font(int(sz * s), bold); tw = d.textlength(t, font=f)
        d.text((x * W - tw / 2, y * H), t, font=f, fill=col, stroke_width=max(1, int(2 * s)), stroke_fill=(255, 255, 255))
    label("Cubbon Park", 0.50, 0.38, 12, (60, 120, 60))
    label("Lalbagh", 0.45, 0.69, 12, (60, 120, 60))
    label("Ulsoor Lake", 0.63, 0.31, 11, (40, 100, 150))
    label("Hebbal", 0.55, 0.04, 12, (40, 100, 150))
    label("Bellandur Lake", 0.84, 0.86, 11, (40, 100, 150))
    for t, x, y in [("Malleshwaram", 0.30, 0.27), ("MG Road", 0.56, 0.48), ("Indiranagar", 0.75, 0.42), ("Koramangala", 0.62, 0.66),
                    ("Jayanagar", 0.43, 0.80), ("Whitefield", 0.93, 0.30), ("Rajajinagar", 0.17, 0.36), ("Yelahanka", 0.48, -0.0 + 0.015),
                    ("Majestic", 0.37, 0.47), ("HSR Layout", 0.70, 0.80), ("Banashankari", 0.30, 0.86)]:
        label(t, x, y, 12, (70, 70, 70))
    label("BENGALURU", 0.30, 0.60, 17, (110, 110, 120), True)
    return im

if __name__ == "__main__":
    draw_map(1200, 900, 1.6).save("/tmp/claude-0/s/530525117496/scratchpad/broch2/map_test.png")
