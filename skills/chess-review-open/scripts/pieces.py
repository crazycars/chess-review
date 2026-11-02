#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0
"""Self-contained chess piece SVG artwork for generated review pages."""

import json
import sys

SVG_HEAD = '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 45 45">'
SVG_TAIL = '</svg>'

# Project-drawn SVG paths. HelloChess's default chessmonk set was used as a
# visual reference for traditional silhouettes, not copied or embedded here.
# Both sides have a dark outer contour; black pieces use pale internal details.
PIECE_BODIES = {
    'K': (
        '<path d="M22.5 11V3.5m-3 3h6" fill="none" stroke-width="1.9"/>'
        '<path d="M22.5 24c-1.9-3.8-4.1-7.2-3.5-10.4.4-2.4 1.7-3.7 3.5-3.7s3.1 1.3 3.5 3.7c.6 3.2-1.6 6.6-3.5 10.4Z"/>'
        '<path d="M11.4 30C5.8 26.1 2.5 21 5.9 16.6c3.8-5 12.1-3.4 16.6 5.6 4.5-9 12.8-10.6 16.6-5.6 3.4 4.4.1 9.5-5.5 13.4Z"/>'
        '<path d="M7.4 17.4c3-3.7 9-2.7 12.9 4.8l1.3 4.5-8.9 1.6c-5.1-3.6-7.4-7.3-5.3-10.9Z" fill="{shade}" stroke="none"/>'
        '<path d="M22.5 22.2v6.4" fill="none" stroke="{detail}"/>'
        '<path d="M10.8 29.8q11.7-4.5 23.4 0v9q-11.7 4.5-23.4 0Z"/>'
        '<path d="M12 33.3q10.5-3.8 21 0m-21 3.5q10.5-3.8 21 0" fill="none" stroke="{detail}"/>'
    ),
    'Q': (
        '<path d="m7.2 13.2 6.8 9.3.3-13 5.2 12.1 3-14.1 3 14.1 5.2-12.1.3 13 6.8-9.3-4 14.9q-11.3 3.6-22.6 0Z"/>'
        '<path d="m30.7 12.5.3 10 4.5-6.1-2.9 10.2-3.7.7Z" fill="{shade}" stroke="none"/>'
        '<circle cx="6.7" cy="11.5" r="2.1"/>'
        '<circle cx="14.2" cy="7.7" r="2.1"/>'
        '<circle cx="22.5" cy="5.5" r="2.2"/>'
        '<circle cx="30.8" cy="7.7" r="2.1"/>'
        '<circle cx="38.3" cy="11.5" r="2.1"/>'
        '<path d="M12 27.5q10.5-3.3 21 0l-2.5 3.7q-.5 1.5 1.2 3.9H13.3q1.7-2.4 1.2-3.9Z"/>'
        '<path d="M28.7 28q-1.3 4 .6 6.2h-3.1q-1.2-2.8-.2-6.6Z" fill="{shade}" stroke="none"/>'
        '<path d="M14.7 31.1q7.8-1.9 15.6 0" fill="none" stroke="{detail}" stroke-width="1.25"/>'
        '<path d="M11.5 35q11-3.2 22 0l1.3 4.5q-12.3 3.6-24.6 0Z"/>'
        '<path d="M12.1 38q10.4-2.7 20.8 0" fill="none" stroke="{detail}" stroke-width="1.25"/>'
    ),
    'R': (
        '<path d="M15.1 17.7h14.8c-.8 4.7-.8 9.6.5 14.1H14.6c1.3-4.5 1.3-9.4.5-14.1Z"/>'
        '<path d="M26.7 18.6h2.2c-.7 4.8-.6 8.8.4 12.1h-3.2c.9-4.4 1-8.2.6-12.1Z" fill="{shade}" stroke="none"/>'
        '<path d="M10.5 8.8h5.8v4h4.1v-4h4.2v4h4.1v-4h5.8v8.4L30 20H15l-4.5-2.8Z"/>'
        '<path d="M11.7 16.5h21.6" fill="none" stroke="{detail}" stroke-width="1.25"/>'
        '<path d="M14.1 31.8q8.4-2 16.8 0l2 3.6H12.1Z"/>'
        '<path d="M10.6 35.2q11.9-2.8 23.8 0l1 4.6q-12.9 3-25.8 0Z"/>'
        '<path d="M11.6 38.2q10.9-2.3 21.8 0" fill="none" stroke="{detail}" stroke-width="1.25"/>'
    ),
    'B': (
        '<path d="M18.3 25h8.4c-.6 4.1.3 6.5 3.8 9.4h-16c3.5-2.9 4.4-5.3 3.8-9.4Z"/>'
        '<path d="M24.5 26h1.4c-.2 3.4.8 5.6 3 7.6h-3.2c-1.4-2.3-1.8-4.8-1.2-7.6Z" fill="{shade}" stroke="none"/>'
        '<path d="M22.5 9.4c-3 2.5-8.1 6.3-8.1 10.8 0 4.1 3.2 6.2 8.1 6.2s8.1-2.1 8.1-6.2c0-4.5-5.1-8.3-8.1-10.8Z"/>'
        '<path d="M24.3 12.1c3 2.6 5 5.3 5 8.1 0 2.6-1.8 4.4-5.1 4.9 2.8-3.2 3-7.5.1-13Z" fill="{shade}" stroke="none"/>'
        '<circle cx="22.5" cy="7.2" r="2.2"/>'
        '<path d="m24.8 13.4-5.1 6.2" fill="none" stroke="{detail}" stroke-width="1.8"/>'
        '<path d="M16.4 27q6.1-1.9 12.2 0" fill="none" stroke="{detail}" stroke-width="1.25"/>'
        '<path d="M12.7 35q9.8-3.5 19.6 0l2.2 4.4q-12 4.2-24 0Z"/>'
        '<path d="M12.7 38.1q9.8-2.8 19.6 0" fill="none" stroke="{detail}" stroke-width="1.25"/>'
    ),
    'N': (
        '<path d="M14.5 12.9 13.8 5.4q4 1.3 5.7 5.3l1.4 3.1Z"/>'
        '<path d="M13.1 39.5c.2-4.3 2.6-7.2 6-10.5 2.5-2.5 4.1-5.5 4.7-9.1-2.7 4.3-5.9 5.1-8.5 7.7l-3 3.3c-.9.9-2 .9-3 .3l-3.5-2.3c-1.6-1-1.6-2.8-.7-4.5l5.6-9.6c.8-3.5 3.8-5.4 7.4-6.5l2.8-4c1.4 1.3 2 3.1 2.2 5 7.9.4 12.7 6.2 14.7 13.3 1.6 5.3 2.1 11 2.1 16.9Z"/>'
        '<path d="M24.7 11.3c7.5 1.7 10.4 9.1 11.4 15.9.6 3.5.8 6.9.9 10.7h-3.1c.3-10.9-1.9-20.3-9.2-26.6Z" fill="{shade}" stroke="none"/>'
        '<path d="m15.8 12.3-.5-3.6 2.8 2.4Z" fill="{detail}" stroke="none"/>'
        '<path d="M14.4 17.6q1.1-3.1 3.8-3.5-1.1 3.2-3.8 3.5Z" fill="{detail}" stroke="none"/>'
        '<ellipse cx="8.1" cy="26.3" rx=".8" ry="1.3" fill="{detail}" stroke="none"/>'
        '<path d="m10.8 30.4 1.3-2.2M23.8 19.9c-.7 6.3-3.1 8.7-6.4 12" fill="none" stroke="{detail}" stroke-width="1.2"/>'
    ),
    'P': (
        '<path d="M18.8 23.4h7.4c-1.5 4.8-.7 8 4.5 11.6H14.3c5.2-3.6 6-6.8 4.5-11.6Z"/>'
        '<path d="M23.9 24.2h1.3c-1 4.5-.1 7.1 3.4 9.9h-3.2c-2.1-2.6-2.7-5.9-1.5-9.9Z" fill="{shade}" stroke="none"/>'
        '<path d="M18.4 20.6q4.1-1.5 8.2 0l2 3.2q-6.1 2.2-12.2 0Z"/>'
        '<circle cx="22.5" cy="15.5" r="5.2"/>'
        '<path d="M24.7 11.9a4.2 4.2 0 0 1-4.4 7.2c4.1.1 5.6-3.1 4.4-7.2Z" fill="{shade}" stroke="none"/>'
        '<path d="M18.1 23.3q4.4 1.3 8.8 0" fill="none" stroke="{detail}" stroke-width="1.1"/>'
        '<path d="M13.3 35.8q9.2-3.4 18.4 0l1.7 4q-10.9 3.2-21.8 0Z"/>'
        '<path d="M14 38.3q8.5-2.3 17 0" fill="none" stroke="{detail}" stroke-width="1.25"/>'
    ),
}

# On the black side these seams would disappear into the solid silhouette.
BLACK_DETAILS = {
    'k': ('M12 28C7 24 5.5 20.7 8.1 17.7c3.2-3.6 9.7-1.2 12.9 5.5'
          'M24 23.2c3.2-6.7 9.7-9.1 12.9-5.5C39.5 20.7 38 24 33 28'
          'M22.5 12q-4 5 0 9 4-4 0-9'),
}


def piece_svg(key):
    white = key.isupper()
    fill = '#fafaf7' if white else '#252729'
    stroke = '#181a1c'
    accent = '#111317' if white else '#fbfaf4'
    detail = '#252729' if white else '#d5d6d2'
    shade = '#d3d4d0' if white else '#65696a'
    body = PIECE_BODIES[key.upper()].format(accent=accent, detail=detail, shade=shade)
    if key in BLACK_DETAILS:
        body += (f'<path d="{BLACK_DETAILS[key]}" fill="none" '
                 f'stroke="{detail}" stroke-width="1.25"/>')
    return (SVG_HEAD
            + f'<g fill="{fill}" stroke="{stroke}" stroke-width="1.55" '
              'stroke-linejoin="round" stroke-linecap="round">'
            + body + '</g>' + SVG_TAIL)


PIECE_SVG = {key: piece_svg(key) for key in 'KQRBNPkqrbnp'}


if __name__ == '__main__':
    if len(sys.argv) == 2:
        with open(sys.argv[1], 'w', encoding='utf-8') as fh:
            json.dump(PIECE_SVG, fh, ensure_ascii=False, separators=(', ', ': '))
        print('wrote', sys.argv[1])
    else:
        print(sorted(PIECE_SVG))
