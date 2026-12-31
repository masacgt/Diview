"""Select today's or a missed, unpublished XTKS session for scheduled sync."""

from __future__ import annotations

from datetime import date, datetime
import json
import os
from pathlib import Path
from zoneinfo import ZoneInfo

import boto3
from botocore.exceptions import ClientError
import pandas as pd

from exchange_session_calendar import calendar_for_dates, latest_completed_xtks_session


JST = ZoneInfo("Asia/Tokyo")


def latest_completed_session(now: datetime) -> date:
    return latest_completed_xtks_session(now)


def publication_state() -> tuple[str | None, bool]:
    account = os.environ["CLOUDFLARE_ACCOUNT_ID"].strip()
    bucket = os.environ["R2_BUCKET"].strip()
    client = boto3.client(
        "s3",
        endpoint_url=f"https://{account}.r2.cloudflarestorage.com",
        aws_access_key_id=os.environ["R2_ACCESS_KEY_ID"].strip(),
        aws_secret_access_key=os.environ["R2_SECRET_ACCESS_KEY"].strip(),
        region_name="auto",
    )
    key = "market/yfinance/v2/schedules/current.json"
    try:
        response = client.get_object(Bucket=bucket, Key=key)
    except ClientError as exc:
        code = str((exc.response.get("Error") or {}).get("Code") or "")
        if code in {"NoSuchKey", "404", "NotFound"}:
            return None, False
        raise
    body = response["Body"]
    try:
        state = json.loads(body.read().decode("utf-8"))
    finally:
        body.close()
    if not isinstance(state, dict) or not isinstance(state.get("retry_pending", False), bool):
        raise ValueError("Invalid R2 schedule")
    value = state.get("active_session_date")
    if not value:
        return None, False
    normalized = date.fromisoformat(str(value)).isoformat()
    if normalized != str(value):
        raise ValueError(f"Invalid active XTKS session date in R2: {value!r}")
    return normalized, state.get("retry_pending", False)


def main() -> int:
    now = datetime.now(JST)
    today_jst = now.date()
    calendar = calendar_for_dates("XTKS", today_jst)
    is_session = bool(calendar.is_session(pd.Timestamp(today_jst)))
    manual_override = os.environ.get("ALLOW_CLOSED_MARKET", "false").lower() in {"1", "true", "yes"}
    session_date = latest_completed_session(now)

    if manual_override:
        is_open = True
        print("Manual run requested; allowing collection outside a Tokyo trading session.")
    elif os.environ.get("RECOVER_UNPUBLISHED_ONLY", "").lower() == "true":
        active_date, retry_pending = publication_state()
        is_open = not active_date or active_date < session_date.isoformat() or (
            active_date == session_date.isoformat() and retry_pending
        )
        print(f"Recovery check: latest closed session={session_date}, active={active_date}, "
              f"retry_pending={retry_pending}, collect={is_open}")
    elif is_session:
        # A scheduled run can start after midnight. Use the latest close available
        # when the collector starts, and pass that exact date into the sync job.
        is_open = True
        print(f"Modeled XTKS session for {today_jst}: scheduled OPEN; selected completed-session candidate {session_date}.")
    else:
        active_date, _ = publication_state()
        is_open = active_date != session_date.isoformat()
        if is_open:
            print(
                f"Modeled XTKS calendar is closed on {today_jst}; recovering unpublished session candidate "
                f"{session_date} (active generation: {active_date or 'none'})."
            )
        else:
            print(
                f"Modeled XTKS calendar is closed on {today_jst}; latest completed-session candidate "
                f"{session_date} is already published. Skipping collection."
            )

    github_output = Path(os.environ["GITHUB_OUTPUT"]) if "GITHUB_OUTPUT" in os.environ else None
    if github_output:
        with github_output.open("a", encoding="utf-8") as output:
            output.write(f"is_open={'true' if is_open else 'false'}\n")
            output.write(f"session_date={session_date.isoformat()}\n")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
