# Licensing and dependencies

This skill's own scripts, HTML templates, documentation, fictional examples, and the Android / iOS / coach-proxy application source in this repository are released under the **GNU General Public License version 3 (GPL-3.0)**. See [LICENSE](../../LICENSE) and [COPYING](../../COPYING).

Required Notice: Copyright 2026 Mission Nine Lab Inc. (https://github.com/kevina0817-ctrl/chess-review-skill)

Anyone may use, copy, modify and share this software under GPLv3. Corresponding source for store / binary distributions must be offered as described in [docs/SOURCE_OFFER.md](../../docs/SOURCE_OFFER.md) and the in-app source-offer pages.

A historical PolyForm Noncommercial 1.0.0 text may exist as `LICENSE.PolyForm-Noncommercial-1.0.0.bak` for reference only; it no longer governs this repository.

Third-party components keep their own licenses. GPL-3.0 above applies to this project's own files only:

- Stockfish 19, by the Stockfish developers: GPL-3.0. Bundled as unmodified official desktop / Android / WASM builds under `vendor/stockfish/`, `android/…/jniLibs/`, and `ios/…/stockfish/`, each with upstream attribution (see manifests). The apps start Stockfish as a separate process (or WASM worker) and talk to it only over UCI; they do not link against or modify the engine sources. https://stockfishchess.org/download/ · https://github.com/official-stockfish/Stockfish
- python-chess (`chess` on PyPI), by Niklas Fiekas and contributors: GPL-3.0-or-later. On desktop installed via pip; on Android redistributed via Chaquopy. https://python-chess.readthedocs.io/en/latest/#license
- Chess piece artwork: original project SVG silhouettes in `scripts/pieces.py`, redistributed in generated review pages and the iOS/Android app resources. No third-party piece artwork is bundled.
- Chaquopy: MIT (Android Python runtime).
- Playwright, by Microsoft: Apache-2.0. Optional browser-testing dependency. https://github.com/microsoft/playwright

The example PGNs use fictional participant names and are teaching sequences, not personal game records. This repository contains no personal review archive or hosting configuration.
