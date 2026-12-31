#!/usr/bin/env bash
set -euo pipefail

MEDIA_JSON=$(python3 .github/scripts/build_telegram_payload.py --mode media-group)
curl -sS "https://api.telegram.org/bot${BOT_TOKEN}/sendMediaGroup" \
  -F "chat_id=${CHANNEL_ID}" \
  -F "media=${MEDIA_JSON}" \
  -F marketRelease="@$MARKET_FILE"
