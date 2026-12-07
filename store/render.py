"""Renders the Google Play graphics: python store/render.py <output folder>

- icon-512.png: the app icon, 512×512, 32-bit PNG (store/icon.svg).
- feature-graphic-1024x500.png: the feature graphic, 24-bit PNG without alpha
  (store/feature-graphic.html).

Uses headless Microsoft Edge to draw them (exact SVG and text rendering) and Pillow to crop and
convert. Windows only, as is (the Edge path below).
"""
import os
import subprocess
import sys
import tempfile

from PIL import Image

EDGE = r'C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe'
HERE = os.path.dirname(os.path.abspath(__file__))


def screenshot(page, out, width, height):
    """Draws `page` (a file path) in a larger window, then crops it to width×height."""
    with tempfile.TemporaryDirectory() as tmp:
        shot = os.path.join(tmp, 'shot.png')
        subprocess.run(
            [
                EDGE,
                '--headless=new',
                '--disable-gpu',
                '--hide-scrollbars',
                # Greyscale text edges: subpixel smoothing leaves colour fringes in an image.
                '--disable-lcd-text',
                '--force-device-scale-factor=1',
                f'--user-data-dir={os.path.join(tmp, "profile")}',
                f'--window-size={width + 200},{height + 200}',
                f'--screenshot={shot}',
                'file:///' + page.replace('\\', '/'),
            ],
            check=True,
            capture_output=True,
        )
        return Image.open(shot).crop((0, 0, width, height))


def main():
    out = sys.argv[1] if len(sys.argv) > 1 else os.path.join(HERE, 'out')
    os.makedirs(out, exist_ok=True)
    with tempfile.TemporaryDirectory() as tmp:
        page = os.path.join(tmp, 'icon.html')
        with open(os.path.join(HERE, 'icon.svg'), encoding='utf-8') as svg, open(page, 'w', encoding='utf-8') as html:
            html.write('<!doctype html><html><body style="margin:0;background:#000">' + svg.read() + '</body></html>')
        icon = screenshot(page, os.path.join(out, 'icon-512.png'), 512, 512).convert('RGBA')
    icon.save(os.path.join(out, 'icon-512.png'), optimize=True)
    graphic = screenshot(os.path.join(HERE, 'feature-graphic.html'), None, 1024, 500).convert('RGB')
    graphic.save(os.path.join(out, 'feature-graphic-1024x500.png'), optimize=True)
    for name in ('icon-512.png', 'feature-graphic-1024x500.png'):
        path = os.path.join(out, name)
        with Image.open(path) as image:
            print(f'{path}: {image.size[0]}x{image.size[1]} {image.mode}, {os.path.getsize(path) // 1024} KB')


if __name__ == '__main__':
    main()
