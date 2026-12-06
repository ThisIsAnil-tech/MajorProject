import asyncio

from fastapi import APIRouter, HTTPException, Query, WebSocket, WebSocketDisconnect, status

from app.core.security import user_from_token
from app.services.hub import hub

router = APIRouter(tags=["live"])


@router.websocket("/api/v1/ws")
async def live(ws: WebSocket, token: str = Query(...)) -> None:
    """Live feed for responders: {"type": "sos.new" | "sos.updated", "event": SosEventOut}.

    Browsers cannot set headers on a WebSocket, so the JWT travels in the query
    string. Use TLS (wss://) in production so it is not exposed.
    """
    try:
        user = await user_from_token(token)
    except HTTPException:
        await ws.close(code=status.WS_1008_POLICY_VIOLATION)
        return
    if user["role"] not in ("responder", "admin"):
        await ws.close(code=status.WS_1008_POLICY_VIOLATION)
        return
    await ws.accept()
    await hub.join(ws)
    try:
        await ws.send_json({"type": "hello", "user": user["name"]})
        while True:
            # Clients may send "ping"; anything else is ignored. A 60 s silence
            # check keeps dead sockets from piling up behind proxies.
            try:
                msg = await asyncio.wait_for(ws.receive_text(), timeout=60)
            except TimeoutError:
                await ws.send_json({"type": "ping"})
                continue
            if msg == "ping":
                await ws.send_json({"type": "pong"})
    except WebSocketDisconnect:
        pass
    finally:
        await hub.leave(ws)
