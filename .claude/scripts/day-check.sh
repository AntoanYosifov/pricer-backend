#!/usr/bin/env bash
# Is the Spar price data of one day good? Usage: day-check.sh [YYYY-MM-DD], default today in Vienna.
# Exit 0: a run succeeded that day and every listing in the seed file has a price. 1: not good. 2: no answer from the database. 64: usage.
# A past day is compared with the listings of today, so a later seed change can show products as missing.
set -euo pipefail

day=${1-$(TZ=Europe/Vienna date +%F)}
[[ $# -le 1 && $day =~ ^[0-9]{4}-[0-9]{2}-[0-9]{2}$ ]] || { echo "usage: day-check.sh [YYYY-MM-DD]" >&2; exit 64; }

# db-read.sh prints a table, so every line of the answer carries a marker: @ for the report, ! for a problem.
sql="
WITH run AS (
    SELECT i.* FROM ingestion_run i JOIN retailer r ON r.id = i.retailer_id
    WHERE r.code = 'spar' AND i.kind = 'PRICE' AND (i.started_at AT TIME ZONE 'Europe/Vienna')::date = DATE '$day'
), any_listing AS (
    SELECT rp.removed_from_seed_at IS NOT NULL AS removed, p.slug, rp.external_id, coalesce(po.status, 'MISSING') AS state
    FROM retailer_product rp
    JOIN retailer r ON r.id = rp.retailer_id AND r.code = 'spar'
    JOIN product p ON p.id = rp.product_id
    LEFT JOIN outlet o ON o.retailer_id = r.id AND o.is_default
    LEFT JOIN price_observation po
        ON po.retailer_product_id = rp.id AND po.outlet_id = o.id AND po.observed_on = DATE '$day'
), listing AS (
    SELECT * FROM any_listing WHERE NOT removed
), line AS (
    SELECT 1 AS part, to_char(started_at, 'YYYYMMDDHH24MISS') AS position,
           '@run ' || to_char(started_at AT TIME ZONE 'Europe/Vienna', 'HH24:MI') || ' ' || status
               || coalesce(': ' || replace(error, E'\n', ' '), '') AS text
    FROM run
    UNION ALL
    SELECT 2, '', '@' || count(*) FILTER (WHERE state = 'OK') || ' of ' || count(*) || ' listings priced, '
           || count(*) FILTER (WHERE state = 'UNAVAILABLE') || ' unavailable, '
           || count(*) FILTER (WHERE state = 'MISSING') || ' missing'
    FROM listing
    UNION ALL
    SELECT 2, 'removed', '@' || count(*) || ' more removed from the seed file, not judged' FROM any_listing WHERE removed
    HAVING count(*) > 0
    UNION ALL
    SELECT 3, '', '!no successful run' WHERE NOT EXISTS (SELECT FROM run WHERE status = 'SUCCESS')
    UNION ALL
    SELECT 3, '', '!no listings' WHERE NOT EXISTS (SELECT FROM listing)
    UNION ALL
    SELECT 4, slug, '!' || lower(state) || ': ' || slug || ' (' || external_id || ')' FROM listing WHERE state <> 'OK'
)
SELECT text FROM line ORDER BY part, position"

answer=$("$(dirname "${BASH_SOURCE[0]}")/db-read.sh" "$sql") || { echo "day-check.sh: the query failed, see the error above" >&2; exit 2; }
report=$(sed -nE 's/^ *[@!]//p' <<<"$answer" | sed -E 's/ +$//')
[[ -n $report ]] || { echo "day-check.sh: the database gave no answer" >&2; exit 2; }

echo "Spar prices for $day"
echo "$report"
if grep -qE '^ *!' <<<"$answer"; then
  echo "NOT GOOD"
  exit 1
fi
echo "GOOD"
