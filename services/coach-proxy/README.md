# Hosted coach proxy (Path C)

Minimal OpenAI-compatible reverse proxy so the Android/iOS apps can call
`BuildConfig.HOSTED_COACH_URL` without a user-supplied API key.

## Contract

- `POST /v1/chat/completions` — same body as OpenAI; Authorization `Bearer device-<ANDROID_ID|installUUID>`
- Server maps device tokens to a daily quota (default 3) unless a premium claim is present
- Upstream: set `UPSTREAM_BASE_URL` + `UPSTREAM_API_KEY` (e.g. Zhipu / OpenAI)

## Run locally

```bash
cd services/coach-proxy
pip install -r requirements.txt
export UPSTREAM_BASE_URL=https://open.bigmodel.cn/api/paas/v4/
export UPSTREAM_API_KEY=sk-...
uvicorn app:app --host 0.0.0.0 --port 8080
```

Point the app at `http://10.0.2.2:8080/v1/` (emulator) or your LAN IP for device testing.
For production, put this behind TLS and set `HOSTED_COACH_URL` in `android/app/build.gradle.kts`.
