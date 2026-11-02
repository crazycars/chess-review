# Corresponding source for distributed builds

Application code/templates are GPL-3.0. Distribute the complete corresponding source for the exact binary with build instructions and existing copyright/dependency notices.

## Android public listing candidate

- **Operator (store):** Johns0n (individual) · `cuishen.cheng@gmail.com`
- **Corresponding source URL:** https://github.com/crazycars/chess-review-skill
- **Source revision (workspace HEAD at metadata write):** `14e6d0a77b509caee5d87b7dc8aef2ea96da97ec`
- **Privacy policy URL:** https://raw.githubusercontent.com/crazycars/chess-review-skill/main/docs/privacy.md

Before store upload, push/mirror this workspace (including the commit above or a later tagged release) to `crazycars/chess-review-skill`, then update `android/release-metadata.json` and the in-app `source-offer.html` if the revision changes.

android/stockfish-manifest.json records engine/network hashes and provenance. Rebuild with android/build-engine.py and NDK 28.2.13676358. The source is unmodified; Android ARM64 NEON build options include 16 KB ELF alignment.

Before public release:

1. Freeze the actual source revision shipped in the APK and keep complete corresponding source, dependency sources and rebuild instructions.
2. Publish a stable matching source/weights download and verify its hashes.
3. Update android/release-metadata.json and the in-app legal/source-offer.html with the matching version and actual URL.
4. Preserve LICENSE/COPYING, skills/chess-review-open/NOTICE.md, upstream Stockfish Copying.txt and dependency notices.

Signing secrets and user API keys are not corresponding source and must never be included.

Other platforms require their own matching source/provenance; this note does not establish a source offer for other IPA/desktop binaries.
