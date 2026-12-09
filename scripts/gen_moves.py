#!/usr/bin/env python3
"""Generates assets/cat_parts/moves.toml: the side-view action poses a cat
uses when it plays with a toy (walking, stalking, leaping, landing, rearing
up to swat).

Each pose is a little skeleton: a torso that can tilt, four two-bone legs
solved by IK to where the paws should be, and the side-view head from the
running frames. It is drawn into a region mask (b fur, c chest, f paws, ...)
at the large size, the same letters a hand-drawn mask uses, so the game
paints, shrinks and mirrors it like any other part.

Space: x is in fine columns, y in "units" of half a fine row, because a fine
cell is about twice as tall as it is wide. Angles are in degrees; a positive
pitch lifts the nose.

    python3 scripts/gen_moves.py > assets/cat_parts/moves.toml
"""
import math

# The running cat's head (bases/*.toml [[run]]), from its ear tips down to the chin.
HEAD = [
    "....p......p",
    "...bi.....bib",
    "..biib...biibb",
    ".bbbbbbbbbbbbbb",
    "bbbbbbbbbbbbeebb",
    "...bbbbbbbbbbekbbb",
    ".....bbbbbbbbbbbcnww",
    "......bbbbbbbbcc_/",
    ".......bbbbcccc..www",
    "........cccc",
]
# Where the head joins the neck, in HEAD's cells, and the anchors on it.
HEAD_NECK = (3, 9)
HEAD_ANCHORS = {"hat": (8, 3), "face": (12, 5), "neck": (2, 9)}

GROUND = 40.0
A, B = 16.5, 8.6           # torso half-length and half-depth
FRONT = (11.0, 10.5, 2.5)  # upper bone, lower bone, thickness
HIND = (12.0, 11.5, 2.9)


class Pose:
    def __init__(self, cx=23.0, cy=19.0, pitch=0.0, stretch=1.0, squash=1.0):
        self.cx, self.cy, self.pitch = cx, cy, math.radians(pitch)
        self.a, self.b = A * stretch, B * squash

    def world(self, u, v):
        c, s = math.cos(self.pitch), math.sin(self.pitch)
        return (self.cx + u * c + v * s, self.cy - u * s + v * c)

    def local(self, x, y):
        dx, dy = x - self.cx, y - self.cy
        c, s = math.cos(self.pitch), math.sin(self.pitch)
        return (dx * c - dy * s, dx * s + dy * c)

    def shoulder(self):
        return self.world(0.52 * self.a, 0.35 * self.b)

    def hip(self):
        return self.world(-0.58 * self.a, 0.3 * self.b)


def ik(root, target, l1, l2, bend):
    """The knee of a two-bone leg from root to target; bend is -1 (knee to the rear) or 1."""
    dx, dy = target[0] - root[0], target[1] - root[1]
    d = max(min(math.hypot(dx, dy), l1 + l2 - 1e-6), abs(l1 - l2) + 1e-6)
    ang = math.atan2(dy, dx)
    k = math.acos(max(-1.0, min(1.0, (l1 * l1 + d * d - l2 * l2) / (2 * l1 * d))))
    # In screen space (y down) a counter-clockwise turn from root->target puts the knee to the rear for a rightward cat.
    a1 = ang - bend * k
    knee = (root[0] + l1 * math.cos(a1), root[1] + l1 * math.sin(a1))
    # The foot: as far as the bones reach toward the target.
    ux, uy = target[0] - knee[0], target[1] - knee[1]
    n = math.hypot(ux, uy) or 1.0
    foot = (knee[0] + ux / n * l2, knee[1] + uy / n * l2)
    return knee, foot


def seg_dist(p, a, b):
    ax, ay = b[0] - a[0], b[1] - a[1]
    t = ((p[0] - a[0]) * ax + (p[1] - a[1]) * ay) / (ax * ax + ay * ay or 1.0)
    t = max(0.0, min(1.0, t))
    return math.hypot(p[0] - a[0] - t * ax, p[1] - a[1] - t * ay), t


class Leg:
    def __init__(self, root, target, bones, bend, far):
        self.root, self.bones, self.far = root, bones, far
        self.knee, self.foot = ik(root, target, bones[0], bones[1], bend)

    def covers(self, p):
        """'b', 'f' or None for a point."""
        r = self.bones[2] * (0.82 if self.far else 1.0)
        if math.hypot((p[0] - self.foot[0]) / 1.05, (p[1] - self.foot[1]) / 0.75) <= r * 0.85:
            return "f"
        d1, _ = seg_dist(p, self.root, self.knee)
        if d1 <= r * 1.15:
            return "b"
        d2, t = seg_dist(p, self.knee, self.foot)
        if d2 <= r * (1.0 - 0.25 * t):
            return "b"
        return None


def torso(pose, p):
    u, v = pose.local(*p)
    # Deeper at the chest than at the loins.
    b = pose.b * (1.0 + 0.12 * max(0.0, u / pose.a)) - 1.0 * max(0.0, -u / pose.a)
    e = abs(u / pose.a) ** 2.3 + abs(v / b) ** 2.3
    if e > 1.0:
        return None
    if u > 0.35 * pose.a and v > -0.1 * b and (u / pose.a - 0.35) * 1.6 + v / b > 0.25:
        return "c"
    return "b"


def draw(pose, front, hind, head_dy=0.0, head_dx=0.0):
    """front/hind: ((near target), (far target)) for the paws, in world units."""
    W, H = 80, 44
    OX, OY = 8, 10  # spare columns and rows round the drawing, trimmed off at the end
    grid = [[" "] * W for _ in range(H)]
    sh, hp = pose.shoulder(), pose.hip()
    # The head, on the front of the torso where the neck rises.
    neck = pose.world(0.68 * pose.a, -0.72 * pose.b)
    ox = round(neck[0] + head_dx) - HEAD_NECK[0]
    oy = round((neck[1] + head_dy) / 2.0) - HEAD_NECK[1]
    neck_base = pose.world(0.5 * pose.a, -0.15 * pose.b)
    neck_top = (ox + 8.0, 2.0 * (oy + 6))
    legs = [
        Leg((hp[0] - 1.5, hp[1]), hind[1], HIND, 1, True),
        Leg((sh[0] - 1.5, sh[1]), front[1], FRONT, 1, True),
        Leg(hp, hind[0], HIND, 1, False),
        Leg(sh, front[0], FRONT, 1, False),
    ]
    for j in range(H):
        for i in range(W):
            p = (i - OX + 0.5, 2 * (j - OY) + 1.0)
            ch = None
            far = [l for l in legs if l.far]
            near = [l for l in legs if not l.far]
            for l in far:
                ch = l.covers(p) or ch
            t = torso(pose, p)
            if t:
                ch = t
            elif seg_dist(p, neck_base, neck_top)[0] <= 6.5:
                ch = "c" if p[1] > neck_base[1] - 2 and p[0] > neck_base[0] + 1 else "b"
            for l in near:
                ch = l.covers(p) or ch
            # A seam between a near leg and the far one behind it.
            if ch is None:
                continue
            grid[j][i] = ch
    for y, row in enumerate(HEAD):
        for x, ch in enumerate(row):
            if ch == ".":
                continue
            gy, gx = oy + y + OY, ox + x + OX
            if 0 <= gy < H and 0 <= gx < W:
                if ch == "w" and grid[gy][gx] != " ":
                    continue
                grid[gy][gx] = ch
    anchors = {k: (ox + x + OX, oy + y + OY) for k, (x, y) in HEAD_ANCHORS.items()}
    tail = pose.world(-0.92 * pose.a, -0.45 * pose.b)
    back = pose.world(-0.1 * pose.a, -pose.b)
    anchors["tail"] = (round(tail[0]) + OX, round(tail[1] / 2.0) + OY)
    anchors["back"] = (round(back[0]) + OX, round(back[1] / 2.0) + OY)
    # The body's balance point, which the game moves along the cat's path.
    anchors["centre"] = (round(pose.cx) + OX, round(pose.cy / 2.0) + OY)
    return trim(grid, anchors)


def trim(grid, anchors):
    rows = [r for r in range(len(grid)) if any(c != " " for c in grid[r])]
    cols = [c for c in range(len(grid[0])) if any(grid[r][c] != " " for r in range(len(grid)))]
    y0, y1, x0, x1 = rows[0], rows[-1] + 1, cols[0], cols[-1] + 1
    out = ["".join(grid[r][x0:x1]).rstrip().replace(" ", ".") for r in range(y0, y1)]
    return out, {k: (x - x0, y - y0) for k, (x, y) in anchors.items()}


def on_ground(x):
    return (x, GROUND)


def walk(k):
    """A four-beat walk; k is 0..3."""
    ph = k / 4.0 * 2 * math.pi
    sw = 6.5
    p = Pose(cy=17.5 + 0.6 * math.cos(2 * ph))
    sh, hp = p.shoulder(), p.hip()

    def foot(base, phase):
        lift = max(0.0, math.sin(phase)) * 3.5
        return (base + sw * math.cos(phase), GROUND - lift)

    front = (foot(sh[0] + 1, ph), foot(sh[0], ph + math.pi))
    hind = (foot(hp[0] - 1, ph + math.pi * 0.5), foot(hp[0] - 2, ph + math.pi * 1.5))
    return draw(p, front, hind)


def stalk(k):
    """Low and creeping, shoulders up, belly near the floor; k 0..1 is the wiggle."""
    p = Pose(cy=26.5, pitch=-2.0 + (3.0 if k else 0.0), squash=0.92)
    sh, hp = p.shoulder(), p.hip()
    front = (on_ground(sh[0] + 5), on_ground(sh[0] + 1))
    hind = (on_ground(hp[0] + 3 + (1.5 if k else 0)), on_ground(hp[0] + 0.5))
    return draw(p, front, hind, head_dy=5.0, head_dx=2.0)


def crouch():
    """Loaded to spring: haunches gathered, chin down, weight on the hind legs."""
    p = Pose(cy=27.5, pitch=6.0, squash=0.95, stretch=0.92)
    sh, hp = p.shoulder(), p.hip()
    front = (on_ground(sh[0] + 3), on_ground(sh[0]))
    hind = (on_ground(hp[0] + 6), on_ground(hp[0] + 4))
    return draw(p, front, hind, head_dy=3.0)


def takeoff():
    """Hind legs straightening behind, forelegs lifting, nose up."""
    p = Pose(cy=19.0, pitch=30.0, stretch=1.05, squash=0.92)
    sh, hp = p.shoulder(), p.hip()
    front = ((sh[0] + 8, sh[1] + 6), (sh[0] + 4, sh[1] + 9))
    hind = ((hp[0] - 9, GROUND), (hp[0] - 12, GROUND - 1))
    return draw(p, front, hind)


def stretch():
    """Full stretch in the air: forelegs reaching ahead, hind legs trailing."""
    p = Pose(cy=20.0, pitch=6.0, stretch=1.1, squash=0.85)
    sh, hp = p.shoulder(), p.hip()
    front = ((sh[0] + 16, sh[1] + 9), (sh[0] + 13, sh[1] + 13))
    hind = ((hp[0] - 18, hp[1] + 10), (hp[0] - 15, hp[1] + 14))
    return draw(p, front, hind)


def descend():
    """Coming down nose first: forelegs reaching for the floor, hind legs tucking under."""
    p = Pose(cy=18.0, pitch=-26.0, stretch=1.05, squash=0.92)
    sh, hp = p.shoulder(), p.hip()
    front = ((sh[0] + 8, sh[1] + 20), (sh[0] + 4, sh[1] + 19))
    hind = ((hp[0] + 4, hp[1] + 9), (hp[0] + 1, hp[1] + 11))
    return draw(p, front, hind)


def land():
    """Forepaws planted, elbows giving, hind legs swinging in."""
    p = Pose(cy=24.0, pitch=-12.0, squash=0.96)
    sh, hp = p.shoulder(), p.hip()
    front = (on_ground(sh[0] + 4), on_ground(sh[0] + 1))
    hind = ((hp[0] + 5, GROUND - 4), (hp[0] + 2, GROUND - 3))
    return draw(p, front, hind, head_dy=2.0)


def pin():
    """Pounced: both forepaws pressed down ahead, rump up."""
    p = Pose(cy=26.0, pitch=-9.0, squash=0.95)
    sh, hp = p.shoulder(), p.hip()
    front = (on_ground(sh[0] + 10), on_ground(sh[0] + 8))
    hind = (on_ground(hp[0] + 2), on_ground(hp[0]))
    return draw(p, front, hind, head_dy=3.0, head_dx=2.0)


def rear(k):
    """Up on the hind legs, forepaws batting overhead; k 0..1 swaps the paws."""
    p = Pose(cx=20.0, cy=10.0, pitch=66.0, stretch=0.95)
    sh, hp = p.shoulder(), p.hip()
    up, mid = (sh[0] + 8, sh[1] - 15), (sh[0] + 11, sh[1] - 4)
    front = (up, mid) if k == 0 else (mid, up)
    hind = (on_ground(hp[0] + 2), on_ground(hp[0] - 3))
    return draw(p, front, hind, head_dx=-1.0)


def jump_up():
    """A straight-up leap: body vertical, forepaws high, hind legs hanging."""
    p = Pose(cx=20.0, cy=12.0, pitch=72.0, stretch=1.05)
    sh, hp = p.shoulder(), p.hip()
    front = ((sh[0] + 6, sh[1] - 17), (sh[0] + 9, sh[1] - 13))
    hind = ((hp[0] + 1, hp[1] + 18), (hp[0] - 3, hp[1] + 17))
    return draw(p, front, hind, head_dx=-1.0)


MOVES = [
    ("walk", "A walk, four beats.", [walk(k) for k in range(4)]),
    ("stalk", "Creeping low; the two frames are the rump wiggle before a pounce.", [stalk(0), stalk(1)]),
    ("crouch", "Gathered to spring.", [crouch()]),
    ("leap", "A pounce in the air: taking off, stretched out, coming down.", [takeoff(), stretch(), descend()]),
    ("land", "Forepaws down after a leap.", [land()]),
    ("pin", "Both forepaws on the prey.", [pin()]),
    ("rear", "Up on the hind legs swatting, paws taking turns.", [rear(0), rear(1)]),
    ("jump", "Leaping straight up at something overhead.", [jump_up()]),
]


def main():
    print("# Android-only, generated by scripts/gen_moves.py: edit the script, not this file.")
    print("# Side-view poses (facing right) for playing with toys, shared by every base.")
    print("# Like [[run]], each frame includes the head and its profile ears; the run")
    print("# tail attaches at `tail`. `centre` is the body's balance point, which the")
    print("# game moves along the cat's path.")
    for name, doc, frames in MOVES:
        print()
        print(f"# {doc}")
        print("[[move]]")
        print(f'id = "{name}"')
        for rows, anchors in frames:
            a = ", ".join(f"{k} = [{x}, {y}]" for k, (x, y) in sorted(anchors.items()))
            print("[[move.frame]]")
            print(f"anchors = {{ {a} }}")
            print("mask = '''")
            for r in rows:
                print(r)
            print("'''")


if __name__ == "__main__":
    main()
