from typing import Annotated

import httpx
from fastapi import APIRouter, Depends, Query, Request

from app.core.db import get_db
from app.core.security import CurrentUser
from app.schemas import RiskOut
from app.services.risk import compute_risk

router = APIRouter(prefix="/api/v1/risk", tags=["risk"])


def get_http(request: Request) -> httpx.AsyncClient:
    return request.app.state.http


@router.get("", response_model=RiskOut)
async def risk_at(
    _: CurrentUser,
    http: Annotated[httpx.AsyncClient, Depends(get_http)],
    lat: Annotated[float, Query(ge=-90, le=90)],
    lon: Annotated[float, Query(ge=-180, le=180)],
) -> RiskOut:
    return RiskOut(**await compute_risk(get_db(), http, lat, lon))
