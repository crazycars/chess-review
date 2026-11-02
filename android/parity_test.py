# -*- coding: utf-8 -*-
"""Desktop parity harness: run android_bridge.py exactly as the app would (same functions,
same explicit template paths) against the skill's fictional example, then verify the outputs
structurally. This proves the APK's python path before it ever runs on a device."""
import json
import os
import shutil
import sys
import tempfile

REPO = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
sys.path.insert(0, os.path.join(REPO, "skills", "chess-review-open", "scripts"))
sys.path.insert(0, os.path.join(REPO, "android", "app", "src", "main", "python"))

import android_bridge as ab  # noqa: E402

WORK = os.path.join(REPO, "android", "work-parity")
TEMPLATES = os.path.join(REPO, "android", "app", "src", "main", "assets")
EXAMPLES = os.path.join(REPO, "skills", "chess-review-open", "examples")


def main():
    os.makedirs(WORK, exist_ok=True)

    pgn = open(os.path.join(EXAMPLES, "white.pgn"), encoding="utf-8").read()
    prep = json.loads(ab.prepare(pgn, WORK))
    assert prep["verified_plies"] > 0, prep
    print("[1] prepare ok:", prep["verified_plies"], "plies ·", prep["headers"].get("White"), "vs", prep["headers"].get("Black"))

    # Fabricate a tiny analysis json matching the Kotlin runner's schema (also used for moveNotes).
    positions = json.load(open(os.path.join(WORK, "positions.json"), encoding="utf-8"))
    plies = positions["plies"]

    def legal_pv(ply):
        # guaranteed-legal pv: the move actually played from this ply, in uci form
        st = positions["states"][ply + 1]
        return [st["from"] + st["to"]]

    rows = []
    for i in range(plies):
        row = {
            "ply": i, "move": "%d. %s" % (positions["states"][i]["number"], positions["states"][i + 1].get("san", "")),
            "side": positions["states"][i]["color"], "is_user": positions["states"][i]["color"] == "white",
            "before": {"cp": 30, "mate": None, "rank_score": 30, "depth": 10, "pv_uci": legal_pv(i)},
            "after": {"cp": -60, "mate": None, "rank_score": -60, "depth": 10, "pv_uci": []},
            "loss_rank": 90,
        }
        rows.append(row)
    analysis = {
        "engine": "Stockfish 19 (parity)", "perspective": "white",
        "screen_seconds": 0.3, "refine_seconds": 1.5, "note": "test",
        "headers": positions["headers"], "rows": rows,
        "refined_plies": [next(i for i in range(plies) if positions["states"][i]["color"] == "white")],
    }
    analysis_path = os.path.join(WORK, "analysis.json")
    json.dump(analysis, open(analysis_path, "w", encoding="utf-8"), ensure_ascii=False)

    staging = os.path.join(WORK, "site-staging")
    os.makedirs(staging, exist_ok=True)
    result = json.loads(ab.build_review_html(
        os.path.join(WORK, "normalized.pgn"),
        os.path.join(EXAMPLES, "white-review.json"),
        staging,
        os.path.join(TEMPLATES, "review-template.html"),
        analysis_path,
    ))
    html_path = result["html"]
    assert os.path.isfile(html_path)
    html = open(html_path, encoding="utf-8").read()
    assert "/*__GAME_DATA__*/" not in html, "template placeholder not substituted"
    assert "@@" not in html.replace("@@charset", "") or "@@" not in html, "unresolved placeholders"
    assert "const DATA" in html
    assert '"moveNotes"' in html, "moveNotes missing from built review"
    assert '"classification"' in html and '"classification_label"' in html
    print("[2] build_review_html ok:", os.path.basename(html_path), "·", result["lessons"], "lessons ·", result["positions"], "positions · moveNotes present")

    reviews = os.path.join(WORK, "chess-reviews")
    os.makedirs(reviews, exist_ok=True)
    for name in os.listdir(staging):
        shutil.copy(os.path.join(staging, name), os.path.join(reviews, name))
    lib = json.loads(ab.build_library_index(reviews, os.path.join(TEMPLATES, "library-template.html")))
    index = os.path.join(reviews, "index.html")
    assert os.path.isfile(index)
    assert "chess-review-library:v1" in open(index, encoding="utf-8").read()
    print("[3] build_library_index ok:", lib["games"], "game(s),", lib["lessons"], "lessons")

    prompt = json.loads(ab.build_coach_prompt(os.path.join(WORK, "positions.json"), analysis_path, "white", "2026-09-23", "Asia/Shanghai"))
    assert "review.json" in prompt["user"] and "ply" in prompt["system"]
    assert "引擎在此局面的主变" in prompt["user"], "pv SAN conversion missing from digest"
    assert "不要为每一手写长文" in prompt["system"] or "逐步" in prompt["system"]
    print("[4] build_coach_prompt ok: system", len(prompt["system"]), "chars · user", len(prompt["user"]), "chars")

    print("\nPARITY OK — all four bridge functions behaved like the skill's own scripts.")


if __name__ == "__main__":
    with tempfile.TemporaryDirectory(prefix="chess-android-parity-") as work:
        WORK = work
        main()
