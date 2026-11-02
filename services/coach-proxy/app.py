# SPDX-License-Identifier: GPL-3.0
"""OpenAI-compatible coaching proxy with per-device daily quota."""
from __future__ import annotations

import os
import time
from collections import defaultdict
from typing import Any

import httpx
from fastapi import FastAPI, Header, HTTPException, Request
from fastapi.responses import StreamingResponse

UPSTREAM_BASE = os.environ.get("UPSTREAM_BASE_URL", "https://open.bigmodel.cn/api/paas/v4/").rstrip("/") + "/"
UPSTREAM_KEY = os.environ.get("UPSTREAM_API_KEY", "")
DAILY_QUOTA = int(os.environ.get("DAILY_QUOTA", "3"))

app = FastAPI(title="Chess Review Coach Proxy", version="0.1.0")
_usage: dict[str, dict[str, int]] = defaultdict(lambda: defaultdict(int))


def _day() -> str:
    return time.strftime("%Y-%m-%d", time.gmtime())


def _device_id(authorization: str | None) -> str:
    if not authorization or not authorization.lower().startswith("bearer "):
        raise HTTPException(401, "Bearer device token required")
    token = authorization.split(" ", 1)[1].strip()
    if not token:
        raise HTTPException(401, "empty token")
    return token


@app.get("/health")
def health() -> dict[str, Any]:
    return {"ok": True, "upstream_configured": bool(UPSTREAM_KEY), "quota": DAILY_QUOTA}


@app.post("/v1/chat/completions")
async def chat_completions(request: Request, authorization: str | None = Header(default=None)):
    if not UPSTREAM_KEY:
        raise HTTPException(503, "UPSTREAM_API_KEY not configured")
    device = _device_id(authorization)
    day = _day()
    used = _usage[day][device]
    # Premium bypass header for future Play billing entitlement sync
    premium = request.headers.get("X-Chess-Premium", "").lower() in ("1", "true", "yes")
    if not premium and used >= DAILY_QUOTA:
        raise HTTPException(429, f"daily quota {DAILY_QUOTA} exceeded; use BYO key or upgrade")
    body = await request.body()
    _usage[day][device] = used + 1

    headers = {
        "Authorization": f"Bearer {UPSTREAM_KEY}",
        "Content-Type": "application/json",
    }
    url = UPSTREAM_BASE + "chat/completions"
    # Stream through if client asked for stream
    import json

    try:
        payload = json.loads(body)
    except Exception:
        payload = {}
    stream = bool(payload.get("stream"))

    client = httpx.AsyncClient(timeout=httpx.Timeout(300.0))
    if stream:
        # stream() is an async context manager, not an awaitable. Keep the client
        # and response alive until Starlette finishes forwarding the body.
        try:
            upstream = await client.send(
                client.build_request("POST", url, headers=headers, content=body),
                stream=True,
            )
        except httpx.HTTPError as exc:
            await client.aclose()
            raise HTTPException(502, "Upstream connection failed") from exc
        except BaseException:
            await client.aclose()
            raise

        async def gen():
            try:
                async for chunk in upstream.aiter_bytes():
                    yield chunk
            finally:
                await upstream.aclose()
                await client.aclose()

        return StreamingResponse(
            gen(), status_code=upstream.status_code,
            media_type=upstream.headers.get("content-type", "text/event-stream"),
        )

    try:
        resp = await client.post(url, headers=headers, content=body)
        return StreamingResponse(
            iter([resp.content]),
            status_code=resp.status_code,
            media_type=resp.headers.get("content-type", "application/json"),
        )
    finally:
        await client.aclose()
