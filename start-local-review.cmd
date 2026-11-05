@echo off
cd /d "%~dp0"
py -3 skills\chess-review-open\scripts\serve_review.py --open %*
if errorlevel 1 (
  echo.
  echo Setup: py -3 -m pip install -r skills\chess-review-open\requirements.txt
  echo Details: docs\LOCAL_REVIEW.md
  pause
)
