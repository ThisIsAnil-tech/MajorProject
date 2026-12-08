from collections import Counter
from datetime import UTC, datetime, timedelta
from statistics import median
from typing import Annotated
from zoneinfo import ZoneInfo

from fastapi import APIRouter, Query

from app.core.config import get_settings
from app.core.db import get_db
from app.core.security import Staff
from app.schemas import StatsOut

router = APIRouter(prefix="/api/v1/stats", tags=["stats"])


@router.get("", response_model=StatsOut)
async def stats(_: Staff, days: Annotated[int, Query(ge=1, le=365)] = 30) -> StatsOut:
    db = get_db()
    tz = ZoneInfo(get_settings().display_timezone)
    now = datetime.now(UTC)
    since = now - timedelta(days=days)
    projection = {
        "status": 1,
        "trigger": 1,
        "first_tier": 1,
        "received_at": 1,
        "status_times": 1,
        "created_at": 1,
        "deliveries": 1,
    }
    events = [e async for e in db.sos_events.find({"received_at": {"$gte": since}}, projection)]

    by_status = Counter(e["status"] for e in events)
    ack, resolve = [], []
    for e in events:
        times = e.get("status_times") or {}
        if "ACKNOWLEDGED" in times:
            ack.append((times["ACKNOWLEDGED"] - e["received_at"]).total_seconds())
        if "RESOLVED" in times:
            resolve.append((times["RESOLVED"] - e["received_at"]).total_seconds())

    # one row per local calendar day, zero-filled so charts have no gaps
    per_day = Counter(e["received_at"].astimezone(tz).date() for e in events)
    today = now.astimezone(tz).date()
    daily = [
        {"date": d.isoformat(), "count": per_day.get(d, 0)}
        for d in (today - timedelta(days=i) for i in range(days - 1, -1, -1))
    ]

    # mesh hops of the first copy that arrived, and SOS-created -> server-received time per tier
    hops = Counter()
    latency: dict[str, list[float]] = {}
    for e in events:
        first = (e.get("deliveries") or [{}])[0]
        h = first.get("hop_count", 0)
        hops["3+" if h >= 3 else str(h)] += 1
        if e.get("created_at"):
            # phone and server clocks can differ by a few seconds; never report a negative time
            lat = max(0.0, (e["received_at"] - e["created_at"]).total_seconds())
            latency.setdefault(e["first_tier"], []).append(lat)

    sms = Counter()
    async for row in await db.sms_outbound.aggregate(
        [{"$match": {"created_at": {"$gte": since}}}, {"$group": {"_id": "$status", "n": {"$sum": 1}}}]
    ):
        sms[row["_id"]] = row["n"]

    return StatsOut(
        since=since,
        total=len(events),
        open=by_status.get("OPEN", 0) + by_status.get("ACKNOWLEDGED", 0),
        by_status=dict(by_status),
        by_trigger=dict(Counter(e["trigger"] for e in events)),
        by_tier=dict(Counter(e["first_tier"] for e in events)),
        daily=daily,
        median_ack_s=round(median(ack), 1) if ack else None,
        median_resolve_s=round(median(resolve), 1) if resolve else None,
        sms_outbound=dict(sms),
        by_hops=dict(hops),
        median_delivery_s={t: round(median(v), 1) for t, v in latency.items()},
    )
