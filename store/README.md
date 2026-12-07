# Google Play graphics

- `icon.svg`: the Play icon. The launcher icon's visible area (same gradient, same glyph size),
  full square: Play rounds the corners itself.
- `feature-graphic.html`: the feature graphic (1024×500): the mark, "Estuary" and "All your chats,
  in one inbox." It names no other app: Play reviews graphics for other companies' trademarks.

`python store/render.py <folder>` draws both with headless Edge (Windows) and writes
`icon-512.png` (32-bit PNG) and `feature-graphic-1024x500.png` (24-bit PNG, no alpha), the formats
Play asks for.
