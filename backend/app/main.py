import asyncio
from contextlib import asynccontextmanager

import httpx
from fastapi import FastAPI
from fastapi.middleware.cors import CORSMiddleware

from app.core.config import get_settings
from app.core.db import close_client, ensure_indexes, get_db
from app.routers import auth, config, contacts, devices, risk, sms, sos, stats, ws, zones
from app.services.risk import refresh_zones_forever


@asynccontextmanager
async def lifespan(app: FastAPI):
    get_settings().check_production_secrets()
    await ensure_indexes(get_db())
    app.state.http = httpx.AsyncClient(headers={"User-Agent": "GuardianTour/0.1 (tourist-safety research project)"})
    loop_task = None
    if get_settings().zone_refresh_minutes > 0 and get_settings().app_env != "test":
        loop_task = asyncio.create_task(refresh_zones_forever(get_db(), app.state.http))
    yield
    if loop_task:
        loop_task.cancel()
    await app.state.http.aclose()
    await close_client()


settings = get_settings()
app = FastAPI(title="GuardianTour API", version="0.1.0", lifespan=lifespan)
app.add_middleware(
    CORSMiddleware,
    allow_origins=settings.cors_origin_list,
    allow_credentials=True,
    allow_methods=["*"],
    allow_headers=["*"],
)
for r in (auth, config, devices, contacts, sos, sms, risk, zones, stats, ws):
    app.include_router(r.router)


@app.get("/health")
async def health() -> dict:
    return {"status": "ok"}
