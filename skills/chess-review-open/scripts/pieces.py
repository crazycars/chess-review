#!/usr/bin/env python3
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Original piece graphics for generated review pages.

We render the solid Unicode chess glyphs (U+265A..U+265F) as inline SVG text:
no third-party artwork, no attribution obligations. White pieces are the same
solid glyphs filled light with a dark outline (paint-order keeps the stroke
behind the fill); black pieces are filled dark. All mainstream platforms ship
these glyphs (Noto Sans Symbols / Segoe UI Symbol / Apple Symbols / DejaVu).
"""

GLYPHS = {'K': '♚', 'Q': '♛', 'R': '♜', 'B': '♝', 'N': '♞', 'P': '♟'}


def piece_svg(key):
    glyph = GLYPHS[key.upper()]
    white = key.isupper()
    fill = '#f7f4e9' if white else '#262620'
    stroke = (' stroke="#22302a" stroke-width="1.4" paint-order="stroke"'
              if white else ' stroke="#e8e4d5" stroke-width="0.7" paint-order="stroke"')
    return (
        '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 45 45">'
        '<text x="22.5" y="35.5" font-size="43" text-anchor="middle" '
        'font-family="Noto Sans Symbols 2,Noto Sans Symbols,'
        'Segoe UI Symbol,Apple Symbols,DejaVu Sans,sans-serif" '
        'fill="%s"%s>%s</text></svg>'
    ) % (fill, stroke, glyph)


# Same 12 keys the page template expects (uppercase = white).
PIECE_SVG = {key: piece_svg(key) for key in 'KQRBNPkqrbnp'}

if __name__ == '__main__':
    import json
    import sys
    if len(sys.argv) == 2:  # write the iOS app's pieces.json copy
        with open(sys.argv[1], 'w', encoding='utf-8') as fh:
            json.dump(PIECE_SVG, fh, ensure_ascii=False)
        print('wrote', sys.argv[1])
    else:
        print(sorted(PIECE_SVG))
