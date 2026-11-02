"""Offline regression tests: no real credentials or upstream calls."""
import importlib.util
import json
from pathlib import Path
import unittest
from unittest.mock import patch

import httpx
from fastapi import HTTPException
from starlette.requests import Request

spec = importlib.util.spec_from_file_location('coach_proxy_under_test', Path(__file__).with_name('app.py'))
proxy = importlib.util.module_from_spec(spec)
spec.loader.exec_module(proxy)
AsyncClient = httpx.AsyncClient


def request(stream=True):
    async def receive():
        return {'type': 'http.request', 'body': json.dumps({
            'model': 'test-model', 'stream': stream, 'messages': [{'role': 'user', 'content': 'synthetic test'}],
        }).encode(), 'more_body': False}
    return Request({'type': 'http', 'method': 'POST', 'path': '/', 'headers': []}, receive)


class ProxyTests(unittest.IsolatedAsyncioTestCase):
    async def forward(self, handler, stream=True):
        client = AsyncClient(transport=httpx.MockTransport(handler))
        proxy._usage.clear()
        with patch.object(proxy, 'UPSTREAM_KEY', 'synthetic-test-key'), \
             patch.object(proxy.httpx, 'AsyncClient', return_value=client):
            response = await proxy.chat_completions(request(stream), 'Bearer synthetic-device')
            chunks = [chunk async for chunk in response.body_iterator]
        self.assertTrue(client.is_closed)
        return response, b''.join(chunks)

    async def test_sse_passthrough_and_close(self):
        body = b'data: {"choices":[{"delta":{"content":"ok"}}]}\n\ndata: [DONE]\n\n'
        def upstream(req):
            self.assertEqual(req.headers['authorization'], 'Bearer synthetic-test-key')
            self.assertTrue(json.loads(req.content)['stream'])
            return httpx.Response(200, content=body, headers={'content-type': 'text/event-stream'})
        response, received = await self.forward(upstream)
        self.assertEqual(response.status_code, 200)
        self.assertEqual(received, body)

    async def test_upstream_error_status_is_not_hidden_as_success(self):
        response, body = await self.forward(lambda _: httpx.Response(429, json={'error': 'quota'}))
        self.assertEqual(response.status_code, 429)
        self.assertEqual(json.loads(body), {'error': 'quota'})

    async def test_nonstream_response(self):
        response, body = await self.forward(lambda _: httpx.Response(200, json={'choices': []}), stream=False)
        self.assertEqual(response.status_code, 200)
        self.assertEqual(json.loads(body), {'choices': []})

    async def test_connect_failure_closes_client(self):
        def fail(req):
            raise httpx.ConnectError('synthetic failure', request=req)
        client = AsyncClient(transport=httpx.MockTransport(fail))
        proxy._usage.clear()
        with patch.object(proxy, 'UPSTREAM_KEY', 'synthetic-test-key'), \
             patch.object(proxy.httpx, 'AsyncClient', return_value=client):
            with self.assertRaises(HTTPException) as error:
                await proxy.chat_completions(request(), 'Bearer synthetic-device')
        self.assertEqual(error.exception.status_code, 502)
        self.assertTrue(client.is_closed)


if __name__ == '__main__':
    unittest.main()
