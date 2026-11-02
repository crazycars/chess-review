# Distribution & licensing strategy

Chess Review Open ships three surfaces: an Agent Skill, an Android app, and an iOS app. All reuse Stockfish and related GPL components.

**Current default for public store distribution: Path B** — own code under **GPL-3.0**, with corresponding-source obligations for the whole binary (including bundled Stockfish).

## Goals of this document

1. Keep personal sideload / TestFlight usable without ambiguity.
2. State what must happen before **public** distribution (Play / App Store, website APK, sharing binaries).
3. Point redistributors to the in-app **source offer** and `NOTICE.md`.

## Component matrix

| Component | License | Notes |
|-----------|---------|--------|
| Own Kotlin/Swift/Python/HTML (this repo) | **GPL-3.0** | Path B re-license; see `LICENSE` |
| Stockfish (native / WASM) | GPL-3.0 | Bundled binaries; manifests under `android/` and `ios/` |
| python-chess + original project SVG pieces | GPL-3.0 (project artwork) | Via Chaquopy on Android; pieces.json on iOS |
| Chaquopy | MIT | Android Python runtime |

See `skills/chess-review-open/NOTICE.md` for third-party attribution.

## Personal sideload / private TestFlight

- Installing for yourself (or a closed TestFlight group under Apple’s rules) remains fine.
- Corresponding source is this public repository (same as for store builds).

## Public distribution (store, website APK, sharing binaries)

Before publishing an APK/IPA to others you must:

1. **GPL corresponding source:** Offer complete corresponding source for the distributed binary under GPLv3, including build scripts needed to regenerate the app that embeds GPL code. Keep license texts and attribution. Checklist: [SOURCE_OFFER.md](SOURCE_OFFER.md).
2. **Own code:** Already GPL-3.0 in this repository (Path B). No separate Mission Nine commercial grant is required for store upload under this posture.
3. **Privacy:** Ship a privacy policy URL (this repo’s `privacy.md` is the baseline) and complete store data-safety / nutrition-label forms. Disclose LLM / hosted-coach traffic as applicable.
4. **Source offer:** Keep the in-app “GPL source offer” page accurate (GitHub URL + contact email + tag/commit for the shipped build).

## Product paths

| Path | License posture | Notes |
|------|-----------------|--------|
| A. Skill + sideload only | GPL-3.0 (same tree) | Always available |
| **B. Public store (default)** | Own code GPL-3.0 + GPL engines | **Current**; see [STORE_RELEASE.md](STORE_RELEASE.md) |
| C. Proprietary commercial dual-license | Optional written grant from Mission Nine Lab for a non-GPL proprietary build | Not required for Path B store apps |

Engineering checklist for store uploads: [STORE_RELEASE.md](STORE_RELEASE.md).

## Contact

Corresponding-source and licensing questions: info@mission9lab.com  
Repository: https://github.com/kevina0817-ctrl/chess-review-skill
