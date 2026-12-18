"""Standalone interactive test panel WebSocket server for Stride PROTOCOL_v1."""

from __future__ import annotations

import argparse
import asyncio
import json
import time
from typing import Any


def main() -> None:
    parser = argparse.ArgumentParser(description="Stride Anticheat Test Panel WS Server (PROTOCOL_v1)")
    parser.add_argument("--host", default="127.0.0.1")
    parser.add_argument("--port", type=int, default=8765)
    parser.add_argument("--token", default="stride-test-token")
    args = parser.parse_args()

    try:
        import websockets
    except ImportError:
        print("Install websockets in a virtualenv (e.g. `uv run --with websockets python test_panel_server.py`)")
        raise SystemExit(1)

    async def handle_agent(ws: Any) -> None:
        raw_auth = await ws.recv()
        env = json.loads(raw_auth)
        payload = env.get("payload", {})
        if env.get("type") != "auth" or payload.get("token") != args.token:
            await ws.send(json.dumps({
                "v": 1,
                "type": "auth_error",
                "id": env.get("id"),
                "serverId": env.get("serverId", "unknown"),
                "ts": int(time.time() * 1000),
                "payload": {"code": "INVALID_TOKEN", "message": "Rejected invalid token"},
            }))
            await ws.close(4001, "Invalid token")
            return

        server_id = payload["serverId"]
        print(f"[Panel] Authenticated server '{server_id}' (plugin={payload.get('pluginVersion')})")
        await ws.send(json.dumps({
            "v": 1,
            "type": "auth_ok",
            "id": env.get("id"),
            "serverId": server_id,
            "ts": int(time.time() * 1000),
            "payload": {"sessionId": f"sess-{server_id}", "acceptedProtocol": 1},
        }))

        # Fetch stats & safe settings on connect
        for idx, cmd in enumerate(("get_stats", "get_settings", "banwave_list")):
            await ws.send(json.dumps({
                "v": 1,
                "type": cmd,
                "id": f"init-{idx}",
                "serverId": server_id,
                "ts": int(time.time() * 1000),
                "payload": {},
            }))

        async for msg in ws:
            print(f"[{server_id}] <- {msg}")

    async def runner() -> None:
        async with websockets.serve(handle_agent, args.host, args.port):
            print(f"[Panel] Listening on ws://{args.host}:{args.port} (token={args.token})")
            await asyncio.Future()

    asyncio.run(runner())


if __name__ == "__main__":
    main()
