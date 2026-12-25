"""Generate all Microsoft Store MSIX visual assets and Partner Center listing artwork.

Source: desktop/src/main/resources/icon.png (512x512 RGBA)
Outputs:
  - desktop/packaging/msix/Assets/*.png
  - desktop/packaging/store-listing/assets/*.png
"""

from __future__ import annotations

import math
from pathlib import Path
from PIL import Image, ImageDraw, ImageFont

REPO_ROOT = Path(__file__).resolve().parents[3]
SRC_ICON = REPO_ROOT / "desktop" / "src" / "main" / "resources" / "icon.png"
FONT_DIR = REPO_ROOT / "desktop" / "src" / "main" / "resources" / "font"
MSIX_ASSETS = REPO_ROOT / "desktop" / "packaging" / "msix" / "Assets"
STORE_ASSETS = REPO_ROOT / "desktop" / "packaging" / "store-listing" / "assets"

BG_DARK = (18, 22, 34, 255)      # #121622
BG_GLOW = (72, 89, 130, 255)     # #485982 (matches desktop-signin.html)
TEXT_WHITE = (248, 250, 252, 255)
TEXT_MUTED = (165, 180, 212, 255)


def load_font(name: str, size: int) -> ImageFont.FreeTypeFont | ImageFont.ImageFont:
    candidates = [
        FONT_DIR / name,
        Path(r"C:\Windows\Fonts\segoeuib.ttf" if "bold" in name.lower() else r"C:\Windows\Fonts\segoeui.ttf"),
    ]
    for path in candidates:
        if path.exists():
            return ImageFont.truetype(str(path), size=size)
    return ImageFont.load_default()


def make_gradient_bg(width: int, height: int, glow_cx: float = 0.5, glow_cy: float = 0.45) -> Image.Image:
    base = Image.new("RGBA", (width, height), BG_DARK)
    overlay = Image.new("RGBA", (width, height), (0, 0, 0, 0))
    px = overlay.load()
    cx, cy = width * glow_cx, height * glow_cy
    radius = max(width, height) * 0.65
    for y in range(height):
        dy = y - cy
        for x in range(width):
            dx = x - cx
            dist = math.sqrt(dx * dx + dy * dy) / radius
            if dist < 1.0:
                alpha = int(((1.0 - dist) ** 2.2) * 115)
                px[x, y] = (BG_GLOW[0], BG_GLOW[1], BG_GLOW[2], alpha)
    return Image.alpha_composite(base, overlay)


def fit_icon_centered(
    icon: Image.Image,
    width: int,
    height: int,
    icon_box_frac: float = 0.66,
    bg_mode: str = "transparent",
    y_offset_frac: float = 0.0,
) -> Image.Image:
    if bg_mode == "gradient":
        canvas = make_gradient_bg(width, height)
    elif bg_mode == "solid":
        canvas = Image.new("RGBA", (width, height), BG_DARK)
    else:
        canvas = Image.new("RGBA", (width, height), (0, 0, 0, 0))

    max_dim = max(1, int(round(min(width, height) * icon_box_frac)))
    resized = icon.resize((max_dim, max_dim), Image.Resampling.LANCZOS)
    x = (width - max_dim) // 2
    y = int((height - max_dim) / 2 + height * y_offset_frac)
    canvas.alpha_composite(resized, (x, y))
    return canvas


def draw_centered_text(
    draw: ImageDraw.ImageDraw,
    cx: float,
    y: float,
    text: str,
    font: ImageFont.FreeTypeFont | ImageFont.ImageFont,
    fill: tuple[int, int, int, int],
) -> None:
    bbox = draw.textbbox((0, 0), text, font=font)
    tw = bbox[2] - bbox[0]
    draw.text((cx - tw / 2, y), text, font=font, fill=fill)


def main() -> None:
    if not SRC_ICON.exists():
        raise FileNotFoundError(f"Source icon missing: {SRC_ICON}")

    MSIX_ASSETS.mkdir(parents=True, exist_ok=True)
    STORE_ASSETS.mkdir(parents=True, exist_ok=True)

    icon = Image.open(SRC_ICON).convert("RGBA")

    # Trim outer transparent margin so optical sizing is crisp across all scales
    bbox = icon.getbbox()
    if bbox:
        icon = icon.crop(bbox)

    # 1. MSIX scaled assets (strict MRT naming — no bare duplicate filename)
    scale_factors = [100, 125, 150, 200, 400]

    # StoreLogo (50x50 base)
    for scale in scale_factors:
        s = int(round(50 * scale / 100))
        fit_icon_centered(icon, s, s, icon_box_frac=0.92, bg_mode="transparent").save(
            MSIX_ASSETS / f"StoreLogo.scale-{scale}.png", "PNG"
        )

    # Square44x44Logo (app list / taskbar)
    for scale in scale_factors:
        s = int(round(44 * scale / 100))
        fit_icon_centered(icon, s, s, icon_box_frac=0.90, bg_mode="transparent").save(
            MSIX_ASSETS / f"Square44x44Logo.scale-{scale}.png", "PNG"
        )
    for ts in [16, 24, 32, 48, 256]:
        img = fit_icon_centered(icon, ts, ts, icon_box_frac=0.94, bg_mode="transparent")
        img.save(MSIX_ASSETS / f"Square44x44Logo.targetsize-{ts}.png", "PNG")
        img.save(MSIX_ASSETS / f"Square44x44Logo.targetsize-{ts}_altform-unplated.png", "PNG")
        img.save(MSIX_ASSETS / f"Square44x44Logo.targetsize-{ts}_altform-lightunplated.png", "PNG")

    # Square71x71Logo (small tile)
    for scale in scale_factors:
        s = int(round(71 * scale / 100))
        fit_icon_centered(icon, s, s, icon_box_frac=0.68, bg_mode="transparent").save(
            MSIX_ASSETS / f"Square71x71Logo.scale-{scale}.png", "PNG"
        )

    # Square150x150Logo (medium tile — leave bottom margin for tile name)
    for scale in scale_factors:
        s = int(round(150 * scale / 100))
        fit_icon_centered(icon, s, s, icon_box_frac=0.58, bg_mode="transparent", y_offset_frac=-0.06).save(
            MSIX_ASSETS / f"Square150x150Logo.scale-{scale}.png", "PNG"
        )

    # Square310x310Logo (large tile)
    for scale in [100, 125, 150, 200]:
        s = int(round(310 * scale / 100))
        fit_icon_centered(icon, s, s, icon_box_frac=0.54, bg_mode="transparent", y_offset_frac=-0.04).save(
            MSIX_ASSETS / f"Square310x310Logo.scale-{scale}.png", "PNG"
        )

    # Wide310x150Logo (wide tile)
    for scale in [100, 125, 150, 200]:
        w = int(round(310 * scale / 100))
        h = int(round(150 * scale / 100))
        fit_icon_centered(icon, w, h, icon_box_frac=0.62, bg_mode="transparent", y_offset_frac=-0.05).save(
            MSIX_ASSETS / f"Wide310x150Logo.scale-{scale}.png", "PNG"
        )

    # SplashScreen (620x300)
    for scale in [100, 125, 150, 200]:
        w = int(round(620 * scale / 100))
        h = int(round(300 * scale / 100))
        fit_icon_centered(icon, w, h, icon_box_frac=0.52, bg_mode="solid").save(
            MSIX_ASSETS / f"SplashScreen.scale-{scale}.png", "PNG"
        )

    # 2. Partner Center Store Listing Artwork
    fit_icon_centered(icon, 300, 300, icon_box_frac=0.92, bg_mode="solid").convert("RGB").save(
        STORE_ASSETS / "StoreIcon_300x300.png", "PNG"
    )

    # BoxArt 1080x1080
    box = make_gradient_bg(1080, 1080, glow_cx=0.5, glow_cy=0.42)
    b_icon = icon.resize((420, 420), Image.Resampling.LANCZOS)
    box.alpha_composite(b_icon, ((1080 - 420) // 2, 220))
    draw = ImageDraw.Draw(box)
    draw_centered_text(draw, 540, 695, "TrustDrop", load_font("sf_pro_display_bold.otf", 96), TEXT_WHITE)
    draw_centered_text(draw, 540, 825, "Trusted Cross-Device File Sharing", load_font("sf_pro_display_medium.otf", 38), TEXT_MUTED)
    box.convert("RGB").save(STORE_ASSETS / "BoxArt_1080x1080.png", "PNG")

    # PosterArt 720x1080
    poster = make_gradient_bg(720, 1080, glow_cx=0.5, glow_cy=0.38)
    p_icon = icon.resize((320, 320), Image.Resampling.LANCZOS)
    poster.alpha_composite(p_icon, ((720 - 320) // 2, 240))
    draw = ImageDraw.Draw(poster)
    draw_centered_text(draw, 360, 620, "TrustDrop", load_font("sf_pro_display_bold.otf", 84), TEXT_WHITE)
    draw_centered_text(draw, 360, 738, "LAN Direct · WebRTC P2P", load_font("sf_pro_display_semibold.otf", 30), TEXT_MUTED)
    draw_centered_text(draw, 360, 786, "End-to-End SHA-256 Verified", load_font("sf_pro_display_regular.otf", 26), TEXT_MUTED)
    poster.convert("RGB").save(STORE_ASSETS / "PosterArt_720x1080.png", "PNG")

    # HeroBanner 1920x1080
    hero = make_gradient_bg(1920, 1080, glow_cx=0.30, glow_cy=0.50)
    h_icon = icon.resize((380, 380), Image.Resampling.LANCZOS)
    hero.alpha_composite(h_icon, (260, (1080 - 380) // 2))
    draw = ImageDraw.Draw(hero)
    draw.text((730, 370), "TrustDrop", font=load_font("sf_pro_display_bold.otf", 132), fill=TEXT_WHITE)
    draw.text((735, 535), "Share files effortlessly across Windows, Android, TV, Linux & Web.", font=load_font("sf_pro_display_medium.otf", 34), fill=TEXT_MUTED)
    draw.text((735, 598), "Local LAN  •  Encrypted WebRTC P2P  •  SHA-256 Verified", font=load_font("sf_pro_display_semibold.otf", 30), fill=(199, 212, 242, 255))
    hero.convert("RGB").save(STORE_ASSETS / "HeroBanner_1920x1080.png", "PNG")

    print(f"Generated {len(list(MSIX_ASSETS.glob('*.png')))} MSIX assets in {MSIX_ASSETS}")
    print(f"Generated {len(list(STORE_ASSETS.glob('*.png')))} Store listing assets in {STORE_ASSETS}")


if __name__ == "__main__":
    main()
