"""Build RegionLog 1.0.0 Modrinth/CurseForge gallery images and rollback wipe MP4.

Repeatable production script by Kino (KinoCut).
Outputs to the same folder as this script:
  - 01-lookup-hero.png         (1280x720)
  - 02-rollback-before-after.png (1280x720)
  - 03-inspect-mode.png        (1280x720)
  - 04-status-folia.png        (1280x720)
  - 05-rollback-wipe.mp4       (1280x720, ~4.0s H.264 loop-ready)
"""

from __future__ import annotations

import math
import os
import subprocess
from pathlib import Path

import numpy as np
from PIL import Image, ImageDraw, ImageFilter, ImageFont

# Paths
SRC_DIR = Path(r"C:\Users\hanis\OpenBot\Shared\Transfers\912ff030-268f-43de-9936-66d437d33389")
ICON_PATH = Path(r"C:\Users\hanis\OpenBot\Shared\regionlog\assets\icon.png")
OUT_DIR = Path(__file__).resolve().parent

SRC_LOOKUP = SRC_DIR / "Screenshot 2026-12-27 184740.png"
SRC_BEFORE = SRC_DIR / "Screenshot 2026-12-27 184849.png"
SRC_AFTER = SRC_DIR / "Screenshot 2026-12-27 184938.png"
SRC_INSPECT = SRC_DIR / "Screenshot 2026-12-27 185014.png"
SRC_STATUS = SRC_DIR / "Screenshot 2026-12-27 185027.png"

# Brand palette (matched to icon.png)
BG_SLATE = (27, 34, 41)        # #1B2229
PANEL_BORDER = (42, 53, 64)    # #2A3540
ACCENT = (77, 201, 160)        # #4DC9A0
TEXT_MAIN = (238, 243, 247)    # #EEF3F7
TEXT_MUTED = (155, 176, 193)   # #9BB0C1
BEFORE_DOT = (224, 108, 117)   # muted coral #E06C75

W, H = 1280, 720

# Safe clean Minecraft viewport inside 1917x1078 split-screen captures:
# - Left OpenBot window ends at x=960 -> start at 964
# - Top NVIDIA overlay + MC title bar end at y=37 -> start at 42
# - Right floating OpenBot pill starts at x=1847, player arm around x=1790 -> end at 1785
# - Bottom Windows taskbar starts at y=1020, hotbar starts around y=966 -> end at 960
MC_LEFT = 964
MC_TOP = 42
MC_RIGHT = 1785
MC_BOTTOM = 960

# Exact Minecraft chat box bounds across captures
CHAT_LEFT = 965
CHAT_RIGHT = 1625
CHAT_BOTTOM = 937


def load_font(name: str, size: int) -> ImageFont.FreeTypeFont:
    path = Path(r"C:\Windows\Fonts") / name
    return ImageFont.truetype(str(path), size)


FONT_BOLD_28 = load_font("segoeuib.ttf", 28)
FONT_BOLD_22 = load_font("segoeuib.ttf", 22)
FONT_BOLD_18 = load_font("segoeuib.ttf", 18)
FONT_BOLD_15 = load_font("segoeuib.ttf", 15)
FONT_REG_16 = load_font("segoeui.ttf", 16)
FONT_REG_14 = load_font("segoeui.ttf", 14)
FONT_MONO_16 = load_font("CascadiaMono.ttf", 16)
FONT_MONO_14 = load_font("CascadiaMono.ttf", 14)
FONT_MONO_30 = load_font("CascadiaMono.ttf", 30)
FONT_MONO_26 = load_font("CascadiaMono.ttf", 26)
FONT_MONO_13 = load_font("CascadiaMono.ttf", 13)


def open_rgb(path: Path) -> Image.Image:
    return Image.open(path).convert("RGB")


def cover_crop(img: Image.Image, target_w: int, target_h: int, anchor_y: float = 0.5) -> Image.Image:
    """Resize and crop img to fill (target_w, target_h) preserving aspect ratio."""
    sw, sh = img.size
    scale = max(target_w / sw, target_h / sh)
    nw, nh = int(round(sw * scale)), int(round(sh * scale))
    resized = img.resize((nw, nh), Image.Resampling.LANCZOS)
    left = (nw - target_w) // 2
    max_top = nh - target_h
    top = int(round(max_top * max(0.0, min(1.0, anchor_y))))
    return resized.crop((left, top, left + target_w, top + target_h))


def crisp_scale_chat(chat_img: Image.Image, target_w: int) -> Image.Image:
    """Upscale Minecraft bitmap chat crisply without mushy ringing."""
    cw, ch = chat_img.size
    scale = target_w / cw
    target_h = int(round(ch * scale))
    # Near-pixel-art crisp look: mild unsharp after LANCZOS keeps bitmap letters sharp
    # without jagged fractional nearest-neighbor artifacts.
    up = chat_img.resize((target_w, target_h), Image.Resampling.LANCZOS)
    return up.filter(ImageFilter.UnsharpMask(radius=0.8, percent=135, threshold=2))


def make_gradient_overlay(w: int, h: int, top_alpha: int, mid_alpha: int, bot_alpha: int) -> Image.Image:
    """Vertical dark-slate gradient overlay for clean contrast."""
    ys = np.linspace(0.0, 1.0, h)
    # Piecewise linear alpha from top -> mid (0.45) -> bot
    alphas = np.where(
        ys < 0.45,
        top_alpha + (mid_alpha - top_alpha) * (ys / 0.45),
        mid_alpha + (bot_alpha - mid_alpha) * ((ys - 0.45) / 0.55),
    ).astype(np.uint8)
    arr = np.zeros((h, w, 4), dtype=np.uint8)
    arr[:, :, 0] = BG_SLATE[0]
    arr[:, :, 1] = BG_SLATE[1]
    arr[:, :, 2] = BG_SLATE[2]
    arr[:, :, 3] = alphas[:, None]
    return Image.fromarray(arr, mode="RGBA")


def draw_shadow_panel(
    canvas: Image.Image,
    x: int,
    y: int,
    w: int,
    h: int,
    radius: int = 12,
    fill: tuple[int, int, int, int] = (27, 34, 41, 240),
    border: tuple[int, int, int, int] = (42, 53, 64, 255),
    border_width: int = 2,
    shadow_alpha: int = 140,
) -> None:
    """Draw a subtle flat drop shadow + rounded slate panel onto an RGBA canvas."""
    pad = 24
    sh = Image.new("RGBA", (w + pad * 2, h + pad * 2), (0, 0, 0, 0))
    sd = ImageDraw.Draw(sh)
    sd.rounded_rectangle(
        (pad, pad + 8, pad + w, pad + h + 8),
        radius=radius,
        fill=(10, 14, 18, shadow_alpha),
    )
    sh = sh.filter(ImageFilter.GaussianBlur(12))
    canvas.alpha_composite(sh, (x - pad, y - pad))

    panel = Image.new("RGBA", (w, h), (0, 0, 0, 0))
    pd = ImageDraw.Draw(panel)
    pd.rounded_rectangle(
        (0, 0, w - 1, h - 1),
        radius=radius,
        fill=fill,
        outline=border,
        width=border_width,
    )
    canvas.alpha_composite(panel, (x, y))


def draw_brand_lockup(canvas: Image.Image, icon: Image.Image, x: int, y: int, version: str = "1.0.0", pill_bg: bool = True) -> None:
    """Subtle top-left RegionLog brand lockup with crisp pixel-art icon."""
    icon_sz = 34
    ic = icon.resize((icon_sz, icon_sz), Image.Resampling.NEAREST).convert("RGBA")

    text_main = "RegionLog"
    probe = ImageDraw.Draw(canvas)
    tb1 = probe.textbbox((0, 0), text_main, font=FONT_BOLD_18)
    w1 = tb1[2] - tb1[0]
    tb2 = probe.textbbox((0, 0), version, font=FONT_MONO_14)
    w2 = tb2[2] - tb2[0]

    total_w = 12 + icon_sz + 10 + w1 + 8 + w2 + 14
    total_h = 46

    if pill_bg:
        bg = Image.new("RGBA", (total_w, total_h), (0, 0, 0, 0))
        bd = ImageDraw.Draw(bg)
        bd.rounded_rectangle(
            (0, 0, total_w - 1, total_h - 1),
            radius=10,
            fill=(*BG_SLATE, 222),
            outline=(*PANEL_BORDER, 255),
            width=1,
        )
        canvas.alpha_composite(bg, (x, y))

    canvas.alpha_composite(ic, (x + 12, y + (total_h - icon_sz) // 2))
    d = ImageDraw.Draw(canvas)
    tx = x + 12 + icon_sz + 10
    d.text((tx, y + 11), text_main, font=FONT_BOLD_18, fill=(*TEXT_MAIN, 255))
    d.text((tx + w1 + 8, y + 15), version, font=FONT_MONO_14, fill=(*ACCENT, 255))


def draw_top_pill(canvas: Image.Image, text: str, right_x: int, y: int, accent_dot: tuple[int, int, int] | None = None, border_color: tuple[int, int, int] | None = None) -> None:
    """Minimal right-aligned slate tag pill."""
    probe = ImageDraw.Draw(canvas)
    tb = probe.textbbox((0, 0), text, font=FONT_MONO_14)
    tw = tb[2] - tb[0]
    dot_space = 16 if accent_dot else 0
    pw = 16 + dot_space + tw + 16
    ph = 38
    x = right_x - pw

    bg = Image.new("RGBA", (pw, ph), (0, 0, 0, 0))
    bd = ImageDraw.Draw(bg)
    bd.rounded_rectangle(
        (0, 0, pw - 1, ph - 1),
        radius=9,
        fill=(*BG_SLATE, 225),
        outline=(*(border_color or PANEL_BORDER), 255),
        width=1,
    )
    canvas.alpha_composite(bg, (x, y))
    d = ImageDraw.Draw(canvas)
    tx = x + 16
    if accent_dot:
        d.ellipse((tx, y + 14, tx + 9, y + 23), fill=(*accent_dot, 255))
        tx += dot_space
    d.text((tx, y + 10), text, font=FONT_MONO_14, fill=(*TEXT_MAIN, 255))


def draw_label_pill(canvas: Image.Image, text: str, x: int, y: int, dot_color: tuple[int, int, int], border_color: tuple[int, int, int]) -> None:
    """Clean BEFORE / AFTER pill."""
    probe = ImageDraw.Draw(canvas)
    tb = probe.textbbox((0, 0), text, font=FONT_BOLD_15)
    tw = tb[2] - tb[0]
    pw = 14 + 10 + 8 + tw + 14
    ph = 32

    bg = Image.new("RGBA", (pw, ph), (0, 0, 0, 0))
    bd = ImageDraw.Draw(bg)
    bd.rounded_rectangle(
        (0, 0, pw - 1, ph - 1),
        radius=7,
        fill=(*BG_SLATE, 232),
        outline=(*border_color, 255),
        width=2,
    )
    canvas.alpha_composite(bg, (x, y))
    d = ImageDraw.Draw(canvas)
    d.ellipse((x + 13, y + 11, x + 23, y + 21), fill=(*dot_color, 255))
    d.text((x + 31, y + 6), text, font=FONT_BOLD_15, fill=(*TEXT_MAIN, 255))


def build_01_lookup_hero(icon: Image.Image) -> Path:
    src = open_rgb(SRC_LOOKUP)
    # Clean MC background showing sky, clouds, slimes, and open ground (no chat, no hotbar, no arm)
    bg_crop = src.crop((MC_LEFT, 160, MC_RIGHT, 755))
    bg = cover_crop(bg_crop, W, H, anchor_y=0.55).convert("RGBA")
    bg.alpha_composite(make_gradient_overlay(W, H, 120, 40, 175))

    # Subtle top lockup + command tag
    draw_brand_lockup(bg, icon, 28, 24, version="1.0.0", pill_bg=True)
    draw_top_pill(bg, "/rl lookup", W - 28, 28, accent_dot=ACCENT, border_color=PANEL_BORDER)

    # Magnified crisp chat readout
    chat_raw = src.crop((CHAT_LEFT, 756, CHAT_RIGHT, CHAT_BOTTOM))
    chat_w = 1140
    chat_up = crisp_scale_chat(chat_raw, chat_w).convert("RGBA")

    panel_pad_x = 20
    panel_pad_top = 42
    panel_pad_bot = 18
    pw = chat_up.width + panel_pad_x * 2
    ph = chat_up.height + panel_pad_top + panel_pad_bot
    px = (W - pw) // 2
    py = H - ph - 32

    draw_shadow_panel(bg, px, py, pw, ph, radius=12, fill=(*BG_SLATE, 244), border=(*PANEL_BORDER, 255), border_width=2)

    d = ImageDraw.Draw(bg)
    # Subtle teal accent tick + caption
    d.rectangle((px + panel_pad_x, py + 15, px + panel_pad_x + 3, py + 29), fill=(*ACCENT, 255))
    d.text((px + panel_pad_x + 12, py + 12), "IN-GAME LOOKUP", font=FONT_BOLD_15, fill=(*TEXT_MAIN, 255))
    d.text((px + panel_pad_x + 168, py + 14), "Block + container history with clickable coordinates", font=FONT_REG_14, fill=(*TEXT_MUTED, 255))

    # Insert real magnified chat screenshot inside crisp inset border
    cx, cy = px + panel_pad_x, py + panel_pad_top
    bg.paste(chat_up, (cx, cy))
    d.rectangle((cx - 1, cy - 1, cx + chat_up.width, cy + chat_up.height), outline=(*PANEL_BORDER, 255), width=1)

    out_path = OUT_DIR / "01-lookup-hero.png"
    bg.convert("RGB").save(out_path, optimize=True)
    return out_path


def prepare_aligned_rollback_frames() -> tuple[Image.Image, Image.Image, Image.Image]:
    """Return horizon-aligned (before_scene, after_scene, after_chat) crops."""
    before_raw = open_rgb(SRC_BEFORE)
    after_raw = open_rgb(SRC_AFTER)

    # Horizon measured at y=397 in BEFORE and y=359 in AFTER (38px delta)
    # Crop matching 821 x 640 scene frames centered on the crater/restored patch
    # BEFORE: y=180..820 (horizon at 217px down)
    # AFTER:  y=142..782 (horizon at 217px down)
    before_scene = before_raw.crop((MC_LEFT, 180, MC_RIGHT, 820))
    after_scene = after_raw.crop((MC_LEFT, 142, MC_RIGHT, 782))

    # Exact rollback confirmation chat line(s) from AFTER
    after_chat = after_raw.crop((CHAT_LEFT, 864, CHAT_RIGHT, CHAT_BOTTOM))
    return before_scene, after_scene, after_chat


def build_02_rollback_before_after(icon: Image.Image) -> Path:
    before_scene, after_scene, _ = prepare_aligned_rollback_frames()

    canvas = Image.new("RGBA", (W, H), (*BG_SLATE, 255))

    # Clean minimal header bar
    draw_brand_lockup(canvas, icon, 24, 14, version="1.0.0", pill_bg=False)
    d = ImageDraw.Draw(canvas)
    d.text((238, 25), "·  TNT Rollback", font=FONT_BOLD_18, fill=(*TEXT_MUTED, 255))
    draw_top_pill(canvas, "95 blocks restored", W - 24, 18, accent_dot=ACCENT, border_color=PANEL_BORDER)

    # Subtle header divider
    d.line((24, 72, W - 24, 72), fill=(*PANEL_BORDER, 255), width=1)

    # Side-by-side panels filling the full remaining height cleanly
    outer = 24
    gap = 20
    panel_w = (W - outer * 2 - gap) // 2  # 606
    panel_y = 88
    panel_h = H - panel_y - 24  # 608

    before_fit = cover_crop(before_scene, panel_w, panel_h, anchor_y=0.45).convert("RGBA")
    after_fit = cover_crop(after_scene, panel_w, panel_h, anchor_y=0.45).convert("RGBA")

    lx = outer
    rx = outer + panel_w + gap

    # Rounded mask for clean corners
    mask = Image.new("L", (panel_w, panel_h), 0)
    ImageDraw.Draw(mask).rounded_rectangle((0, 0, panel_w - 1, panel_h - 1), radius=10, fill=255)

    canvas.paste(before_fit, (lx, panel_y), mask)
    canvas.paste(after_fit, (rx, panel_y), mask)

    # Subtle borders
    d.rounded_rectangle((lx, panel_y, lx + panel_w - 1, panel_y + panel_h - 1), radius=10, outline=(*PANEL_BORDER, 255), width=2)
    d.rounded_rectangle((rx, panel_y, rx + panel_w - 1, panel_y + panel_h - 1), radius=10, outline=(*ACCENT, 190), width=2)

    # Crisp center vertical accent divider
    mid_x = outer + panel_w + gap // 2
    d.line((mid_x, panel_y + 12, mid_x, panel_y + panel_h - 12), fill=(*ACCENT, 220), width=2)

    # Minimal BEFORE / AFTER pills
    draw_label_pill(canvas, "BEFORE", lx + 16, panel_y + 16, dot_color=BEFORE_DOT, border_color=BEFORE_DOT)
    draw_label_pill(canvas, "AFTER", rx + 16, panel_y + 16, dot_color=ACCENT, border_color=ACCENT)

    out_path = OUT_DIR / "02-rollback-before-after.png"
    canvas.convert("RGB").save(out_path, optimize=True)
    return out_path


def build_03_inspect_mode(icon: Image.Image) -> Path:
    src = open_rgb(SRC_INSPECT)
    # Focus cleanly on the outlined grass_block wireframe (around y=540..630 in source)
    bg_crop = src.crop((MC_LEFT, 150, MC_RIGHT, 845))
    bg = cover_crop(bg_crop, W, H, anchor_y=0.60).convert("RGBA")
    bg.alpha_composite(make_gradient_overlay(W, H, 110, 20, 175))

    draw_brand_lockup(bg, icon, 28, 24, version="1.0.0", pill_bg=True)
    draw_top_pill(bg, "/rl inspect", W - 28, 28, accent_dot=ACCENT, border_color=PANEL_BORDER)

    # Magnified crisp chat readout
    chat_raw = src.crop((CHAT_LEFT, 864, CHAT_RIGHT, CHAT_BOTTOM))
    chat_up = crisp_scale_chat(chat_raw, 1140).convert("RGBA")

    panel_pad_x = 22
    panel_pad_top = 42
    panel_pad_bot = 18
    pw = chat_up.width + panel_pad_x * 2
    ph = chat_up.height + panel_pad_top + panel_pad_bot
    px = (W - pw) // 2
    py = H - ph - 34

    draw_shadow_panel(bg, px, py, pw, ph, radius=12, fill=(*BG_SLATE, 244), border=(*PANEL_BORDER, 255), border_width=2)

    d = ImageDraw.Draw(bg)
    d.rectangle((px + panel_pad_x, py + 15, px + panel_pad_x + 3, py + 29), fill=(*ACCENT, 255))
    d.text((px + panel_pad_x + 12, py + 12), "INSPECT MODE", font=FONT_BOLD_15, fill=(*TEXT_MAIN, 255))
    d.text((px + panel_pad_x + 154, py + 14), "Click any block to inspect its latest history in chat", font=FONT_REG_14, fill=(*TEXT_MUTED, 255))

    cx, cy = px + panel_pad_x, py + panel_pad_top
    bg.paste(chat_up, (cx, cy))
    d.rectangle((cx - 1, cy - 1, cx + chat_up.width, cy + chat_up.height), outline=(*PANEL_BORDER, 255), width=1)

    out_path = OUT_DIR / "03-inspect-mode.png"
    bg.convert("RGB").save(out_path, optimize=True)
    return out_path


def build_04_status_folia(icon: Image.Image) -> Path:
    src = open_rgb(SRC_STATUS)
    # Atmospheric slightly blurred & darkened MC backdrop
    bg_crop = src.crop((MC_LEFT, 160, MC_RIGHT, 840))
    bg = cover_crop(bg_crop, W, H, anchor_y=0.5).filter(ImageFilter.GaussianBlur(5)).convert("RGBA")
    bg.alpha_composite(make_gradient_overlay(W, H, 195, 195, 225))

    draw_brand_lockup(bg, icon, 44, 30, version="1.0.0", pill_bg=True)
    draw_top_pill(bg, "/rl status", W - 44, 34, accent_dot=ACCENT, border_color=PANEL_BORDER)

    # Headline
    d = ImageDraw.Draw(bg)
    d.text((48, 108), "Server Health Readout", font=FONT_BOLD_28, fill=(*TEXT_MAIN, 255))
    d.text((48, 146), "Unedited in-game diagnostics confirming async Folia WAL logging and zero dropped events.", font=FONT_REG_16, fill=(*TEXT_MUTED, 255))

    # Main real chat readout panel
    chat_raw = src.crop((CHAT_LEFT, 846, CHAT_RIGHT, CHAT_BOTTOM))
    chat_up = crisp_scale_chat(chat_raw, 1140).convert("RGBA")

    pad_x = 24
    pad_top = 44
    pad_bot = 22
    pw = chat_up.width + pad_x * 2
    ph = chat_up.height + pad_top + pad_bot
    px = (W - pw) // 2
    py = 194

    draw_shadow_panel(bg, px, py, pw, ph, radius=12, fill=(*BG_SLATE, 248), border=(*PANEL_BORDER, 255), border_width=2)

    d = ImageDraw.Draw(bg)
    d.rectangle((px + pad_x, py + 15, px + pad_x + 3, py + 29), fill=(*ACCENT, 255))
    d.text((px + pad_x + 12, py + 12), "LIVE CHAT CAPTURE", font=FONT_BOLD_15, fill=(*TEXT_MAIN, 255))
    d.text((px + pad_x + 190, py + 14), "Schema: v1  ·  DB Size: 236.0 KB  ·  WAL: 321.9 KB", font=FONT_MONO_13, fill=(*TEXT_MUTED, 255))

    cx, cy = px + pad_x, py + pad_top
    bg.paste(chat_up, (cx, cy))
    d.rectangle((cx - 1, cy - 1, cx + chat_up.width, cy + chat_up.height), outline=(*PANEL_BORDER, 255), width=1)

    # Minimal 4-card exact metric summary strip directly beneath
    cards = [
        ("MODE", "Folia", "Native region threading", True),
        ("JOURNAL", "wal", "SQLite write-ahead log", False),
        ("QUEUE", "0/16384", "Idle write buffer", False),
        ("DROPPED", "0", "Zero lost events", True),
    ]
    gap = 18
    cw = (pw - gap * 3) // 4
    ch = 132
    cy_cards = py + ph + 28

    for i, (label, val, sub, highlight) in enumerate(cards):
        kx = px + i * (cw + gap)
        draw_shadow_panel(
            bg,
            kx,
            cy_cards,
            cw,
            ch,
            radius=12,
            fill=(*BG_SLATE, 245),
            border=(*ACCENT, 165) if highlight else (*PANEL_BORDER, 255),
            border_width=2 if highlight else 1,
            shadow_alpha=90,
        )
        kd = ImageDraw.Draw(bg)
        kd.text((kx + 22, cy_cards + 20), label, font=FONT_BOLD_15, fill=(*TEXT_MUTED, 255))
        vcolor = (*ACCENT, 255) if highlight else (*TEXT_MAIN, 255)
        vfont = FONT_MONO_26 if len(val) > 5 else FONT_MONO_30
        kd.text((kx + 22, cy_cards + 48), val, font=vfont, fill=vcolor)
        kd.text((kx + 22, cy_cards + 94), sub, font=FONT_REG_14, fill=(*TEXT_MUTED, 255))

    # Subtle bottom footnote
    d = ImageDraw.Draw(bg)
    d.text((px + 4, cy_cards + ch + 22), "Rows captured: 140 blocks, 749 container   ·   Active jobs: 0", font=FONT_MONO_14, fill=(*TEXT_MUTED, 255))

    out_path = OUT_DIR / "04-status-folia.png"
    bg.convert("RGB").save(out_path, optimize=True)
    return out_path


def ease_in_out_cubic(t: float) -> float:
    t = max(0.0, min(1.0, t))
    return 4 * t * t * t if t < 0.5 else 1 - pow(-2 * t + 2, 3) / 2


def build_05_rollback_wipe_mp4(icon: Image.Image) -> Path:
    before_scene, after_scene, _ = prepare_aligned_rollback_frames()

    before_full = cover_crop(before_scene, W, H, anchor_y=0.45).convert("RGBA")
    after_full = cover_crop(after_scene, W, H, anchor_y=0.45).convert("RGBA")

    b_arr = np.array(before_full.convert("RGB"))
    a_arr = np.array(after_full.convert("RGB"))

    out_path = OUT_DIR / "05-rollback-wipe.mp4"
    fps = 30
    total_frames = 120  # 4.0 seconds exact

    cmd = [
        "ffmpeg",
        "-y",
        "-f", "rawvideo",
        "-vcodec", "rawvideo",
        "-s", f"{W}x{H}",
        "-pix_fmt", "rgb24",
        "-r", str(fps),
        "-i", "-",
        "-c:v", "libx264",
        "-preset", "slow",
        "-crf", "18",
        "-pix_fmt", "yuv420p",
        "-movflags", "+faststart",
        str(out_path),
    ]

    # Pre-build brand lockup overlay & side-matched pills on transparent layers
    brand_layer = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    draw_brand_lockup(brand_layer, icon, 24, 20, version="1.0.0", pill_bg=True)

    # During wipe: AFTER is on the LEFT, BEFORE is on the RIGHT
    pill_after_left = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    draw_label_pill(pill_after_left, "AFTER", 24, H - 56, dot_color=ACCENT, border_color=ACCENT)

    pill_before_right = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    draw_label_pill(pill_before_right, "BEFORE", W - 130, H - 56, dot_color=BEFORE_DOT, border_color=BEFORE_DOT)

    proc = subprocess.Popen(cmd, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    assert proc.stdin is not None

    for i in range(total_frames):
        t = i / fps
        if t < 0.7:
            wipe_x = 0
            draw_line = False
            mode = "before"
        elif t < 2.0:
            p = ease_in_out_cubic((t - 0.7) / 1.3)
            wipe_x = int(round(p * W))
            draw_line = True
            mode = "wipe"
        elif t < 3.3:
            wipe_x = W
            draw_line = False
            mode = "after"
        else:
            p = ease_in_out_cubic((t - 3.3) / 0.7)
            wipe_x = int(round((1.0 - p) * W))
            draw_line = True
            mode = "wipe"

        frame = b_arr.copy()
        if wipe_x > 0:
            frame[:, :wipe_x] = a_arr[:, :wipe_x]

        img = Image.fromarray(frame, mode="RGB").convert("RGBA")
        if draw_line and 0 < wipe_x < W:
            d = ImageDraw.Draw(img)
            d.rectangle((wipe_x - 2, 0, wipe_x + 2, H), fill=(*ACCENT, 245))
            # Subtle circular handle in center
            cy = H // 2
            d.ellipse((wipe_x - 16, cy - 16, wipe_x + 16, cy + 16), fill=(*BG_SLATE, 240), outline=(*ACCENT, 255), width=2)
            # Minimal left/right chevrons
            d.polygon([(wipe_x - 8, cy), (wipe_x - 3, cy - 5), (wipe_x - 3, cy + 5)], fill=(*TEXT_MAIN, 255))
            d.polygon([(wipe_x + 8, cy), (wipe_x + 3, cy - 5), (wipe_x + 3, cy + 5)], fill=(*TEXT_MAIN, 255))

        img.alpha_composite(brand_layer)
        if mode == "before":
            img.alpha_composite(pill_before_right)
        elif mode == "after":
            img.alpha_composite(pill_after_left)
        else:
            img.alpha_composite(pill_after_left)
            img.alpha_composite(pill_before_right)

        proc.stdin.write(img.convert("RGB").tobytes())

    proc.stdin.close()
    stderr = proc.stderr.read().decode("utf-8", errors="replace") if proc.stderr else ""
    rc = proc.wait()
    if rc != 0:
        raise RuntimeError(f"ffmpeg failed ({rc}): {stderr}")

    return out_path


def main() -> None:
    OUT_DIR.mkdir(parents=True, exist_ok=True)
    icon = Image.open(ICON_PATH).convert("RGBA")

    outputs = [
        build_01_lookup_hero(icon),
        build_02_rollback_before_after(icon),
        build_03_inspect_mode(icon),
        build_04_status_folia(icon),
        build_05_rollback_wipe_mp4(icon),
    ]
    for p in outputs:
        print(f"WROTE {p} ({p.stat().st_size:,} bytes)")


if __name__ == "__main__":
    main()
