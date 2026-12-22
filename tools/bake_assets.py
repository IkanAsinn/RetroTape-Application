#!/usr/bin/env python3
"""Renders every physical-looking UI asset (buttons, plastics, cassettes, icon).

Each asset is a height map + albedo + gloss + metalness, lit once with a studio set-up
(key light top-left, overhead softbox, ambient occlusion). Nothing here is traced from
an existing product.   Needs: numpy, scipy, pillow.   Usage: tools/bake_assets.py [preview.jpg]
"""
import os, sys
from concurrent.futures import ProcessPoolExecutor
import numpy as np
from PIL import Image, ImageDraw, ImageFont
from scipy.ndimage import gaussian_filter as blur

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', 'app/src/main/res')
OUT = os.path.join(ROOT, 'drawable-nodpi')
FONT = os.path.join(ROOT, 'font')
SS = 2


def hexc(s):
    return (np.array([int(s[i:i + 2], 16) for i in (0, 2, 4)]) / 255.0) ** 2.2


def smooth(a, b, x):
    t = np.clip((x - a) / (b - a), 0, 1)
    return t * t * (3 - 2 * t)


class Scene:
    def __init__(self, w, h, bg=None, seed=1, wrap=False):
        self.w, self.h, self.wrap = w, h, wrap
        W, H = w * SS, h * SS
        self.y, self.x = np.mgrid[0:H, 0:W].astype(np.float32) / SS + 0.25
        self.z = np.zeros((H, W), np.float32)
        self.alb = np.zeros((H, W, 3), np.float32)
        self.gloss = np.full((H, W), 0.25, np.float32)
        self.metal = np.zeros((H, W), np.float32)
        self.grain = np.zeros((H, W), np.float32)
        self.emit = np.zeros((H, W, 3), np.float32)
        self.a = np.zeros((H, W), np.float32)
        self.shadow = np.zeros((H, W), np.float32)
        self.rng = np.random.default_rng(seed)
        if bg:
            self.alb[:] = hexc(bg)
            self.a[:] = 1

    # signed distances ---------------------------------------------------
    def rr(self, cx, cy, w, h, r):
        qx, qy = np.abs(self.x - cx) - w / 2 + r, np.abs(self.y - cy) - h / 2 + r
        return np.hypot(np.maximum(qx, 0), np.maximum(qy, 0)) + np.minimum(np.maximum(qx, qy), 0) - r

    def circ(self, cx, cy, r):
        return np.hypot(self.x - cx, self.y - cy) - r

    def ell(self, cx, cy, rx, ry):
        k = np.hypot((self.x - cx) / rx, (self.y - cy) / ry)
        return (k - 1) * min(rx, ry)

    # building -------------------------------------------------------------
    def slab(self, d, dz, bevel, color, gloss=0.3, metal=0.0, grain=0.0, dish=0.0, absolute=None):
        """Raise (dz>0) or sink (dz<0) the region d<0 with a quarter-round edge."""
        m = smooth(0.5, -0.5, d)
        t = np.clip(-d / max(bevel, 0.5), 0, 1)
        prof = np.sqrt(np.clip(1 - (1 - t) ** 2, 0, 1)) if dz >= 0 else smooth(0, 1, t)
        nz = (self.z if absolute is None else absolute) + dz * prof
        if dish:                              # spherical dish (>0) or dome (<0)
            my, mx = np.where(d < 0)
            cy, cx = (my.min() + my.max()) / 2, (mx.min() + mx.max()) / 2
            ry, rx = (my.max() - my.min()) / 2, (mx.max() - mx.min()) / 2
            yy, xx = np.mgrid[0:d.shape[0], 0:d.shape[1]]
            nz = nz + dish * (np.clip(((xx - cx) / rx) ** 2 + ((yy - cy) / ry) ** 2, 0, 2) - 1)
        self.z = self.z * (1 - m) + nz * m
        self.paint(m, color, gloss, metal, grain)
        self.a = np.maximum(self.a, m)
        return m

    def paint(self, m, color, gloss=None, metal=None, grain=None):
        c = hexc(color) if isinstance(color, str) else color
        self.alb = self.alb * (1 - m[..., None]) + c * m[..., None]
        for k, v in (('gloss', gloss), ('metal', metal), ('grain', grain)):
            if v is not None:
                setattr(self, k, getattr(self, k) * (1 - m) + v * m)

    def text(self, s, cx, cy, size, color, font='barlow_bold', rot=0, emboss=0.0, anchor='mm', gloss=None):
        im = Image.new('L', (self.w * SS, self.h * SS), 0)
        f = ImageFont.truetype(f'{FONT}/{font}.ttf', int(size * SS))
        ImageDraw.Draw(im).text((cx * SS, cy * SS), s, 255, font=f, anchor=anchor)
        if rot:
            im = im.rotate(rot, Image.BICUBIC, center=(cx * SS, cy * SS))
        m = np.asarray(im, np.float32) / 255
        self.paint(m, color, gloss)
        self.z += blur(m, 0.8 * SS) * emboss

    # lighting ---------------------------------------------------------------
    def render(self, ao=1.0, drop=0.0, expo=1.0):
        mode = 'wrap' if self.wrap else 'nearest'
        z = blur(self.z, 0.55 * SS, mode=mode) * SS
        n = self.rng.standard_normal(z.shape).astype(np.float32)
        n = blur(n, 0.5 * SS, mode='wrap')
        z = z + n * self.grain * 2.2
        if self.wrap:
            gx, gy = (np.roll(z, -1, 1) - np.roll(z, 1, 1)) / 2, (np.roll(z, -1, 0) - np.roll(z, 1, 0)) / 2
        else:
            gy, gx = np.gradient(z)
        l = np.sqrt(gx * gx + gy * gy + 1)
        nx, ny, nz = -gx / l, -gy / l, 1 / l
        L = np.array([-0.42, -0.68, 0.60]); L /= np.linalg.norm(L)
        diff = np.clip(nx * L[0] + ny * L[1] + nz * L[2], 0, 1)
        sky = 0.5 - 0.5 * ny
        occ = 0
        for s, k in ((3, .5), (9, .35), (22, .25)):
            occ = occ + np.clip(blur(z, s * SS, mode=mode) - z, 0, None) / (s * SS) * k * 1.6
        occ = np.exp(-occ * ao * 1.7)
        # cast shadow from the key light
        sh = np.zeros_like(z)
        for i in range(1, 15):
            dx = i * 1.3 * SS
            o = np.roll(z, (int(dx * 0.68), int(dx * 0.42)), (0, 1))
            sh = np.maximum(sh, np.clip((o - z - dx * 0.75) / (3 * SS), 0, 1))
        sh = blur(sh, 1.6 * SS, mode=mode)
        light = (diff * 1.28 * (1 - 0.72 * sh) + 0.34 * sky + 0.10) * occ
        # reflection of the studio: big softbox above, thin strip left, dark floor
        rx, ry = 2 * nz * nx, 2 * nz * ny
        g = self.gloss
        wid = 0.10 + 0.5 * (1 - g) ** 1.5
        box = smooth(-0.30 + wid, -0.30 - wid, ry) * smooth(-1.05 - wid, -0.80 + wid * .3, ry) * smooth(0.95, 0.35, np.abs(rx))
        strip = np.exp(-((rx + 0.62) / (0.10 + wid * 0.5)) ** 2) * smooth(0.8, 0.2, np.abs(ry)) * 0.55
        rim = np.exp(-((ry - 0.80) / (0.10 + wid * 0.4)) ** 2) * 0.22
        env = 0.06 + box * 1.0 + strip + rim
        envm = 0.30 + 0.32 * (-ry) + box * 0.95 + strip * 0.9 + rim * 1.6 - 0.42 * smooth(0.02, 0.42, ry) * smooth(0.85, 0.5, ry)
        hx, hy, hz = L[0], L[1], L[2] + 1
        hl = np.sqrt(hx * hx + hy * hy + hz * hz)
        spec = np.clip((nx * hx + ny * hy + nz * hz) / hl, 0, 1) ** (12 + 320 * g ** 2)
        fres = 0.045 + 0.5 * (1 - nz) ** 3
        M = self.metal[..., None]
        plastic = self.alb * light[..., None] + ((env * (0.25 + g) * fres * 3.2 + spec * g * 0.55 * (1 - sh)) * occ)[..., None]
        metal = self.alb * ((np.clip(envm, 0.02, None) * 1.25 + spec * 0.6 * g + 0.10 * light) * (0.35 + 0.65 * occ))[..., None]
        c = plastic * (1 - M) + metal * M + self.emit
        c = np.clip(c * expo, 0, None)
        c = np.where(c < 0.7, c, 0.7 + (1 - np.exp(-(c - 0.7) * 2.2)) * 0.32)
        c = np.clip(c, 0, 1) ** (1 / 2.2)
        a = self.a
        if drop:
            s = blur(np.roll(self.a, int(3 * SS), 0), drop * SS) * 0.75
            a2 = a + s * (1 - a)
            c = c * (a / np.maximum(a2, 1e-4))[..., None]
            a = a2
        rgba = np.dstack([c, a])
        im = Image.fromarray((np.clip(rgba, 0, 1) * 255 + 0.5).astype(np.uint8), 'RGBA')
        # premultiplied resize keeps the edges clean
        p = np.asarray(im).astype(np.float32); p[..., :3] *= p[..., 3:] / 255
        p = p.reshape(self.h, SS, self.w, SS, 4).mean((1, 3))
        p[..., :3] /= np.maximum(p[..., 3:] / 255, 1e-3)
        return Image.fromarray(np.clip(p, 0, 255).astype(np.uint8), 'RGBA')


# ---------------------------------------------------------------- buttons ----
def button(w, h, r, color, down, ring='black', gloss=0.35, metal=0.0, grain=0.05, dome=0.0, round_=False, ellipse=False):
    s = Scene(w, h)
    cx, cy, pad = w / 2, h / 2, 13
    f = (lambda k: s.ell(cx, cy, w / 2 - k, h / 2 - k)) if ellipse else \
        (lambda k: s.circ(cx, cy, w / 2 - k)) if round_ else \
        (lambda k: s.rr(cx, cy, w - 2 * k, h - 2 * k, max(r - k * .55, 5)))
    if ring == 'black':
        s.slab(f(pad), 5, 5, '19191a', .45, 0, .02)
        s.slab(f(pad + 8), -9, 4, '060607', .1)
        k = pad + 13
    elif ring == 'chrome':
        s.slab(f(pad), 8, 8, 'c9ccd0', .85, 1)
        s.slab(f(pad + 13), -11, 4, '08080a', .1)
        k = pad + 17
    else:                                   # flush: a thin gap in the housing
        s.slab(f(pad), -8, 3, '060607', .1)
        k = pad + 5
    d = f(k + (1.5 if down else 0))
    lift = 5 if down else 15
    s.slab(d, lift, 11 if not down else 8, color, gloss, metal, grain, dish=-dome if dome else 5.0)
    im = s.render(drop=4, expo=0.72 if down else 1.0)
    return im


def rocker(w, h, color, down, metal=0, gloss=.35):
    return button(w, h, 26, color, down, gloss=gloss, metal=metal)


def dpad(down):
    w, h = 460, 380
    s = Scene(w, h)
    cx, cy = w / 2, h / 2
    s.slab(s.ell(cx, cy, w / 2 - 12, h / 2 - 12), -7, 4, '0a0b0d', .1)
    s.slab(s.ell(cx, cy, w / 2 - 17, h / 2 - 17), 13, 24, 'aeb6bf', .72, .85, 0, dish=6)
    s.slab(s.ell(cx, cy, 92, 72), -12, 5, '08090b', .1)
    d = s.ell(cx, cy, 86 - 2 * down, 66 - 2 * down)
    s.slab(d, 7 if down else 15, 16, 'dfe4e8', .85, .9, 0, dish=-4)
    for dx, dy, a in ((0, -1, 0), (0, 1, 0), (-1, 0, 1), (1, 0, 1)):
        px, py = cx + dx * 158, cy + dy * 122
        t = np.maximum(np.abs((s.x - px) if not a else (s.y - py)) * 0.9 + ((s.y - py) * dy if not a else (s.x - px) * dx) - 7,
                       -((s.y - py) * dy if not a else (s.x - px) * dx) - 7)
        s.paint(smooth(.6, -.6, t), '30363e', .2, 0)
    return s.render(drop=4, expo=.85 if down else 1)


# -------------------------------------------------------------- materials ----
def noise(rng, n, s):
    a = blur(rng.standard_normal((n * SS, n * SS)).astype(np.float32), s * SS, mode='wrap')
    return a / a.std()


def material(kind):
    n = 512
    s = Scene(n, n, wrap=True, seed=7)
    s.a[:] = 1
    r = s.rng
    if kind == 'pebble':                      # moulded camcorder shell
        s.alb[:] = hexc('323336'); s.gloss[:] = .30
        s.z = np.clip(noise(r, n, 2.4), -1.2, 2.2) * .62 + noise(r, n, 1.0) * .16
    elif kind == 'fine':                      # tight matte grain, blue-black
        s.alb[:] = hexc('2b2e35'); s.gloss[:] = .34
        s.z = np.clip(noise(r, n, 1.3), -1, 2) * .32
    elif kind == 'satin':                     # champagne-silver paint on plastic
        s.alb[:] = hexc('b9bbbd') * (1 + noise(r, n, .8)[..., None] * .035); s.gloss[:] = .45; s.metal[:] = .30
        s.z = noise(r, n, .9) * .07
    elif kind == 'brushed':
        a = blur(r.standard_normal((n * SS, n * SS)).astype(np.float32), (.45 * SS, 70 * SS), mode='wrap'); a /= a.std()
        s.alb[:] = hexc('c3c6ca') * (1 + a[..., None] * .10); s.gloss[:] = .6; s.metal[:] = .5
        s.z = a * .035
    elif kind == 'leather':
        N = 900; p = r.random((N, 2)) * n * SS
        from scipy.spatial import cKDTree
        yx = np.mgrid[0:n * SS, 0:n * SS].reshape(2, -1).T
        d, _ = cKDTree(p, boxsize=n * SS).query(yx + noise(r, n, 6).reshape(-1, 1) * 3 % 1, k=2)
        e = (d[:, 1] - d[:, 0]).reshape(n * SS, n * SS) / SS
        s.alb[:] = hexc('26211e'); s.gloss[:] = .42
        s.z = smooth(0, 5.5, e).astype(np.float32) * 2.5 + noise(r, n, 1.0) * .10
    elif kind == 'enamel':                    # hammered grey-beige steel cabinet
        s.alb[:] = hexc('8d8b80') * (1 + noise(r, n, 14)[..., None] * .03); s.gloss[:] = .38
        s.z = noise(r, n, 3.2) * .42
    elif kind == 'phone':                     # soft-touch two-shot shell, steel blue
        s.alb[:] = hexc('46586f') * (1 + noise(r, n, .7)[..., None] * .05); s.gloss[:] = .42; s.metal[:] = .22
        s.z = noise(r, n, .8) * .05
    return s.render(ao=1.2).convert('RGB')


# ------------------------------------------------------------------ media ----
def reel(s, cx, cy, r, tape):
    s.slab(s.circ(cx, cy, r), 1, 1, tape, .75)
    s.slab(s.circ(cx, cy, 31), 4, 3, 'e4e2da', .35)
    s.slab(s.circ(cx, cy, 20), -6, 2, '1a1a1a', .2)
    a = np.arctan2(s.y - cy, s.x - cx)
    teeth = np.maximum(np.abs(np.sin(a * 3)) * 9 - 3.2, np.abs(np.hypot(s.x - cx, s.y - cy) - 17.5) - 4.5)
    s.slab(teeth, 5, 1, 'e4e2da', .35)


def glass(s, d):
    m = smooth(.5, -.5, d)
    sweep = smooth(26, -26, (s.x * .8 + s.y) % 330 - 110) * smooth(-60, -20, (s.x * .8 + s.y) % 330 - 110)
    s.emit += (m * (.012 + .05 * sweep))[..., None]


def screws(s, pts, r=8):
    for x, y in pts:
        s.slab(s.circ(x, y, r), -4, 2, '101010', .3)
        s.slab(s.circ(x, y, r - 2), 2, 2, '8e9092', .7, .9)
        s.paint(smooth(.6, -.6, np.minimum(s.rr(x, y, r * 1.5, 1.8, .4), s.rr(x, y, 1.8, r * 1.5, .4))), '151515', .1, 0)


def m_vhs():
    s = Scene(560, 340)
    s.slab(s.rr(280, 170, 520, 292, 10), 16, 7, '1b1b1d', .34, 0, .10)
    for i in range(9):
        for x in (42, 518):
            s.slab(s.rr(x, 104 + i * 16, 22, 5, 2), 3, 2, '1b1b1d', .34, 0, .05)
    s.slab(s.rr(280, 208, 408, 156, 8), -4, 2, '101012', .5)
    s.slab(s.rr(280, 208, 402, 150, 7), 2, 2, '0b0b0d', .9)
    reel(s, 152, 208, 71, '1c1410'); reel(s, 408, 208, 50, '1c1410')
    lab = s.rr(280, 208, 176, 144, 5)
    s.slab(lab, 5, 1, 'e9e4d6', .16, 0, .03)
    for i, c in enumerate(('d6452c', 'e88a2a', 'efc23f', '3c8f86')):
        s.paint(smooth(.5, -.5, np.maximum(lab, np.abs(s.y - 246 - i * 8) - 4)), c)
    s.text('RETROTAPE', 280, 160, 30, '1d1c1a'); s.text('T-120', 280, 202, 50, '1d1c1a')
    s.text('HIGH GRADE  VIDEO CASSETTE', 280, 233, 11, '1d1c1a', 'barlow_semibold')
    glass(s, np.maximum(s.rr(280, 208, 402, 150, 7), -lab))
    s.slab(s.rr(280, 72, 420, 62, 4), -2, 1, '17171a', .3)
    s.slab(s.rr(280, 72, 414, 56, 3), 2, 1, 'e9e4d6', .15, 0, .03)
    s.text("Liburan '88", 92, 72, 37, '24358f', 'vt323', anchor='lm')
    for y in (86,): s.paint(smooth(.6, -.6, s.rr(280, y, 390, 1.2, .4)), 'a8a294')
    screws(s, ((36, 40), (524, 40), (36, 300), (524, 300)))
    return s.render(drop=9)


def m_hi8():
    s = Scene(560, 340)
    s.slab(s.rr(280, 170, 440, 284, 14), 15, 9, '2c3038', .45, 0, .05)
    s.slab(s.rr(280, 44, 392, 26, 5), 3, 3, '22252b', .5)
    s.slab(s.rr(280, 150, 330, 124, 12), -4, 2, '101114', .5)
    s.slab(s.rr(280, 150, 324, 118, 11), 2, 2, '0b0b0d', .92)
    reel(s, 192, 150, 55, '241a14'); reel(s, 368, 150, 41, '241a14')
    glass(s, s.rr(280, 150, 324, 118, 11))
    lab = s.rr(280, 262, 400, 66, 5)
    s.slab(lab, 3, 1, 'd9dade', .2, 0, .02)
    s.paint(smooth(.5, -.5, np.maximum(lab, s.x - 178)), '5a2f8c')
    s.paint(smooth(.5, -.5, np.maximum(lab, np.abs(s.x - 184) - 5)), 'e0529c')
    s.text('Hi8', 128, 261, 56, 'f4f2f6'); s.text('METAL PARTICLE  90', 206, 250, 25, '23232a', anchor='lm')
    s.text('RETROTAPE  VIDEO 8 mm', 206, 276, 16, '55555e', 'barlow_semibold', anchor='lm')
    screws(s, ((82, 46), (478, 46)), 7)
    return s.render(drop=9)


def m_dv():
    s = Scene(560, 340)
    s.slab(s.rr(280, 170, 400, 280, 16), 15, 9, '70767e', .5, .25, .03)
    s.slab(s.rr(280, 52, 340, 22, 5), 3, 3, '5b6067', .5, .2)
    s.slab(s.rr(312, 150, 262, 124, 14), -4, 2, '14161a', .5)
    s.slab(s.rr(312, 150, 256, 118, 12), 2, 2, '0c0d10', .92)
    reel(s, 246, 150, 48, '1b1512'); reel(s, 378, 150, 42, '1b1512')
    glass(s, s.rr(312, 150, 256, 118, 12))
    s.slab(s.rr(128, 150, 62, 118, 6), 2, 1, '1c4f9c', .35)
    s.text('DV', 128, 150, 62, 'f2f4f8', rot=90)
    s.slab(s.rr(280, 256, 356, 64, 5), 3, 1, 'eceef0', .2, 0, .02)
    s.text('DVM 60', 118, 246, 34, '1c4f9c', anchor='lm'); s.text('DIGITAL VIDEO CASSETTE', 118, 273, 16, '444a55', 'barlow_semibold', anchor='lm')
    s.text('ME', 436, 256, 40, 'b8bcc4', anchor='rm')
    return s.render(drop=9)


def m_phone():
    s = Scene(560, 340)
    cx = 280
    s.slab(s.rr(cx, 170, 156, 316, 46), 20, 22, '4a6184', .62, .25, .01)
    s.slab(s.rr(cx, 108, 126, 132, 18), 2, 4, '101418', .9)
    s.slab(s.rr(cx, 34, 40, 7, 3.5), -4, 2, '050505', .2)
    scr = s.rr(cx, 112, 98, 82, 3)
    m = s.slab(scr, -1, 1, '000000', .9)
    sky = hexc('3d78c4') * (1 - (s.y[..., None] - 70) / 95) + hexc('e8b06a') * ((s.y[..., None] - 70) / 95)
    hill = smooth(1, -1, 132 + 8 * np.sin(s.x * .07) - s.y)[..., None]
    img = sky * (1 - hill) + hexc('27452c') * hill
    q = np.floor(s.x / 3) + np.floor(s.y / 3)
    s.emit += m[..., None] * img * (.72 + .05 * (q[..., None] % 2))
    s.text('RETROTAPE', cx, 57, 11, 'c9d2dc', 'barlow_semibold')
    s.slab(s.ell(cx, 200, 32, 21), 4, 8, 'd5dade', .85, .9)
    s.slab(s.ell(cx, 200, 13, 9), 3, 5, 'f0f2f4', .9, .9)
    for x, c in ((-52, '2e9a4c'), (52, 'c23530')):
        s.slab(s.ell(cx + x, 212, 19, 10), 4, 6, 'cfd5da', .8, .8)
        s.paint(smooth(.6, -.6, s.rr(cx + x, 212, 13, 4, 2)), c, .5, 0)
    for j in range(4):
        for i in range(3):
            y = 238 + j * 20 + (i != 1) * -2
            s.slab(s.ell(cx + (i - 1) * 44, y, 19, 8), 4, 5, 'cfd5da', .8, .75)
            s.text('123456789*0#'[j * 3 + i], cx + (i - 1) * 44, y, 12, '1c2430')
    return s.render(drop=9)


def lens(s, cx, cy, R, ring='b9bcc0', name=''):
    s.slab(s.circ(cx, cy, R), 16, 8, ring, .75, 1)
    s.slab(s.circ(cx, cy, R * .86), -9, 4, '141416', .5)
    s.slab(s.circ(cx, cy, R * .80), 8, 5, '1d1d20', .5)
    if name:
        for i, ch in enumerate(name):
            a = -np.pi * .5 + (i - len(name) / 2) * .135
            s.text(ch, cx + np.cos(a) * R * .70, cy + np.sin(a) * R * .70, R * .115, 'd8d8d4', 'barlow_semibold', rot=-np.degrees(a) - 90)
    s.slab(s.circ(cx, cy, R * .60), -8, 5, '0a0a0c', .7)
    s.slab(s.circ(cx, cy, R * .48), 7, R * .40, '08080c', .97)
    d = np.hypot(s.x - cx, s.y - cy) / (R * .48)
    m = smooth(1.0, .92, d)
    dx, dy = (s.x - cx) / R, (s.y - cy) / R
    s.emit += (m * np.exp(-(((dx + .13) / .17) ** 2 + ((dy + .17) / .09) ** 2)))[..., None] * hexc('8fb4ff') * .85
    s.emit += (m * np.exp(-(((dx - .13) / .10) ** 2 + ((dy - .17) / .06) ** 2)))[..., None] * hexc('c06cff') * .5
    s.emit += (m * smooth(.35, .8, d) * .16)[..., None] * hexc('4a5cff')
    s.emit += (m * smooth(.36, .33, d) * .04)[..., None] * hexc('ff9a5a')


def m_ccd():
    s = Scene(560, 340)
    s.slab(s.rr(400, 40, 74, 26, 9), 10, 6, 'd5d7d9', .8, 1)
    s.slab(s.rr(280, 180, 470, 264, 30), 18, 16, 'c4c7cb', .5, .62, .015)
    s.slab(s.rr(95, 180, 74, 262, 30), 3, 8, 'a3a7ad', .5, .6, .02)
    lens(s, 318, 186, 112, name='RT ZOOM LENS 5.8-17.4mm')
    s.slab(s.rr(182, 92, 82, 40, 7), 2, 3, 'e6e8ea', .9)
    for i in range(12): s.paint(smooth(.5, -.5, s.rr(146 + i * 6.6, 92, 1.4, 34, .3)), 'b4bac2')
    s.slab(s.rr(438, 88, 34, 24, 6), -4, 3, '0a0a0c', .9)
    s.slab(s.circ(462, 142, 7), 2, 3, 'd8432b', .8)
    s.text('RETROTAPE', 95, 178, 25, '3a3e44', rot=90); s.text('3.2 MEGA PIXELS', 462, 286, 13, '3a3e44', anchor='rm') 
    s.text('CCD', 194, 286, 24, '3a3e44')
    return s.render(drop=9)


def m_film():
    s = Scene(560, 340)
    s.slab(s.rr(280, 170, 312, 296, 22), 18, 9, '1b1b1c', .4, 0, .06)
    s.slab(s.circ(270, 176, 122), 3, 4, '202021', .4, 0, .05)
    for r in (118, 104): s.slab(np.abs(s.circ(270, 176, r)) - 1.6, -2, 1, '141414', .3)
    lab = np.maximum(s.circ(270, 176, 96), -s.circ(270, 176, 22))
    s.slab(lab, 2, 1, 'e9a531', .22, 0, .03)
    s.paint(smooth(.5, -.5, np.maximum(lab, np.abs(s.y - 176) - 22)), 'b3261f')
    s.text('RETROTAPE', 270, 121, 23, '33180c'); s.text('SUPER', 211, 176, 25, 'fbf0dc'); s.text('8', 330, 176, 42, 'fbf0dc')
    s.text('COLOR FILM', 270, 216, 21, '33180c'); s.text('15 m / 50 ft', 270, 240, 15, '33180c', 'barlow_semibold')
    s.slab(s.circ(270, 176, 20), 5, 4, 'd9d6cc', .4); s.slab(s.circ(270, 176, 9), -7, 2, '101010', .2)
    s.slab(s.rr(430, 170, 26, 132, 4), -4, 2, '0c0c0c', .3); s.slab(s.rr(430, 170, 17, 124, 2), 2, 1, '6a3d22', .85)
    for i in range(7): s.slab(s.rr(434.5, 116 + i * 18, 5, 8, 1.5), -2, 1, 'f2ead8', .2)
    return s.render(drop=9)


def m_cctv():
    s = Scene(560, 340)
    s.slab(s.rr(280, 26, 60, 44, 6), 8, 5, '8a8c8c', .5, .5)
    s.slab(s.rr(280, 180, 372, 250, 16), 20, 13, 'cfccbf', .36, 0, .05)
    s.slab(s.rr(280, 180, 336, 214, 8), -3, 2, 'b7b4a7', .3, 0, .06)
    lens(s, 252, 182, 98, '2a2b2d', name='RT CCTV LENS 3.6mm 1:1.2')
    s.slab(s.circ(410, 108, 10), 3, 4, '5b0f0b', .9)
    s.emit += np.exp(-(s.circ(410, 108, 0) / 12) ** 2)[..., None] * hexc('ff3a22') * 1.5
    s.text('CAM 01', 410, 150, 26, '33342f'); s.text('RETROTAPE', 410, 252, 20, '33342f'); s.text('SECURITY', 410, 270, 13, '66675f', 'barlow_semibold')
    screws(s, ((124, 86), (436, 274), (124, 274), (436, 86)), 7)
    return s.render(drop=9)


def icon():
    s = Scene(432, 432, bg='242529', seed=3)
    s.grain[:] = .30; s.gloss[:] = .3
    s.z = np.clip(noise(s.rng, 432, 2.6), -1.2, 2.2) * .6
    m = smooth(1, -1, s.circ(216, 216, 124)); s.z *= 1 - m; s.grain *= 1 - m
    lens(s, 216, 216, 122)
    m = smooth(1, -1, s.circ(303, 127, 22)); s.z = s.z * (1 - m) + 14 * m; s.metal *= 1 - m
    s.slab(s.circ(303, 127, 21), 4, 4, '101011', .5)
    s.slab(s.circ(303, 127, 16), 7, 13, 'd3171c', .9)
    s.emit += np.exp(-(s.circ(303, 127, 0) / 13) ** 2)[..., None] * hexc('ff2a20') * .8
    return s.render()


def jobs():
    J = {}
    def b(name, *a, **k):
        for d in (0, 1):
            J[f'{name}_{"down" if d else "up"}'] = (button, a + (d,), k)
    b('btn_rec_black', 300, 300, 0, 'd0141d', round_=True, gloss=.72, dome=17, grain=0)
    b('btn_rec_chrome', 300, 300, 0, 'd0141d', round_=True, gloss=.78, dome=17, grain=0, ring='chrome')
    b('btn_shutter', 300, 300, 0, 'd4d7da', round_=True, gloss=.8, metal=1, grain=0, ring='chrome', dome=16)
    for n, c, k in (('gray', '6b6d70', {}), ('blue', '1660d0', dict(gloss=.5)), ('black', '26272a', {}),
                    ('silver', 'c6c9cd', dict(metal=.75, gloss=.6, grain=0)), ('ivory', 'cbc6b4', {}),
                    ('violet', '5b3a9a', dict(gloss=.5)), ('green', '3a6d58', {})):
        b(f'btn_sq_{n}', 256, 256, 40, c, **k)
    for n, c, k in (('black', '26272a', {}), ('yellow', 'e2b007', dict(gloss=.5)), ('silver', 'c6c9cd', dict(metal=.75, gloss=.6, grain=0)),
                    ('ivory', 'cbc6b4', {}), ('gray', '6b6d70', {}), ('teal', '157f86', dict(gloss=.5)), ('red', 'a8231c', dict(gloss=.5))):
        b(f'btn_rect_{n}', 300, 160, 34, c, **k)
    for n, c, k in (('silver', 'c6c9cd', dict(metal=.85, gloss=.7, grain=0)), ('black', '232427', dict(gloss=.5))):
        b(f'btn_round_{n}', 256, 256, 0, c, round_=True, dome=13, **k)
    b('btn_key', 280, 140, 66, 'ccd2d8', ring='flush', metal=.75, gloss=.72, grain=0, dome=7)
    for d in (0, 1): J[f'btn_dpad_{"down" if d else "up"}'] = (dpad, (d,), {})
    for k in ('pebble', 'fine', 'satin', 'brushed', 'leather', 'enamel', 'phone'): J[f'mat_{k}'] = (material, (k,), {})
    for f in (m_vhs, m_hi8, m_dv, m_phone, m_ccd, m_film, m_cctv): J[f'media_{f.__name__[2:]}'] = (f, (), {})
    J['ic_launcher_art'] = (icon, (), {})
    return J


def run(kv):
    n, (f, a, k) = kv
    im = f(*a, **k)
    im.save(f'{OUT}/{n}.webp', quality=90, method=5)
    return n


if __name__ == '__main__':
    os.makedirs(OUT, exist_ok=True)
    J = jobs()
    with ProcessPoolExecutor(4) as ex:
        names = list(ex.map(run, J.items()))
    if len(sys.argv) > 1:
        W = Image.new('RGB', (1680, 2100), (70, 71, 74)); x = y = 0; rowh = 0
        W.paste(Image.open(f'{OUT}/mat_pebble.webp').resize((1680, 2100)))
        for n in names:
            i = Image.open(f'{OUT}/{n}.webp').convert('RGBA')
            sc = .78 if n.startswith('media') else .5
            i = i.resize((int(i.width * sc), int(i.height * sc)), Image.LANCZOS)
            if x + i.width > 1680: x = 0; y += rowh; rowh = 0
            W.paste(i, (x, y), i); x += i.width; rowh = max(rowh, i.height)
        W.crop((0, 0, 1680, y + rowh)).save(sys.argv[1], quality=88)
