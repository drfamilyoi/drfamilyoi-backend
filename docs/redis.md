# Redis cache (Render Key Value)

Set up 24/11/2026. Everything outside the code is listed here, so it can be rebuilt or removed.

## What exists outside the code

| What | Where | Value |
|---|---|---|
| Key Value instance | Render, workspace DrFamilyOi | `drfamilyoi-cache`, id `red-dc2p784s728c73b8nub0`, **free** (25 MB, 50 connections, no persistence), Singapore (same region as the BE), Valkey 8.1, `maxmemory-policy allkeys-lru` |
| Network | same instance | External traffic blocked (no IP allow-list entries). Internal auth off: only services in the same Render private network can connect |
| Env var | Render service `drfamilyoi-backend` (`srv-dasvblnpn0mc73a8g8lg`) | `REDIS_URL=redis://red-dc2p784s728c73b8nub0:6379` (set 24/11, triggered deploy `dep-dc2p9obm8hqs7386usmg`) |

Nothing else: no Supabase change, no migration, no secret.

## What is cached

`JsonCache` (`src/main/java/com/dfoi/drfamilyoi/cache/`). **Fail-open**: without `REDIS_URL`, or with
Redis down or slow (500 ms timeout), every read goes to Supabase as before. Keys are `prefix:sha256(...)`,
so no user id or text is readable in Redis.

| Prefix | What | TTL | Dropped early |
|---|---|---|---|
| `dir` | `GET /api/v1/consultations/pharmacists` (both the legacy and `ranked-v1` pages), per viewer + page, fees included | 30 s | no — `on_duty` is toggled straight in Supabase, so the TTL is the bound |
| `rx` | `find_drugs` / `find_foods` RPC result by exact name list (AI chat agent, `/ai/medication-check`) | 24 h | no — see "drug data reload" |
| `aicap` | the 30 messages/hour anti-abuse counter of `/ai/chat` and OCR (`SpendCap`) | 1 h window | — |
| `hist` | `POST /api/v1/history/{rpc}`: `consultation_history`, `consultation_history_item`, `consultation_history_totals` (084), per user | 30 s | `histgen` generation bump on `POST …/consultations/{id}/end` and `…/rating`, for both patient and pharmacist |
| `slots` | `GET /api/v1/bookings/slots` (068 `slots`), per pharmacist, shared by every viewer (the free slots do not depend on who asks; the `fee` is added after the cache) | 15 s | `slotsgen` generation bump on every booking change the BE sees: quota booking create (also on 409/4101), paid booking created, accept, reject, sweep that expired something, and a booking checkout (slot hold). Changes made elsewhere (schedule edits, hold expiry, subscription expiry job) are bounded by the TTL; a stale slot only costs a 409/4101 that S55 handles by reloading. DFOI-491 |

Not cached: Gemini answers (each reply depends on the whole conversation, the profile and the safety
rules), payments, quota (`ai_quota_reserve`), anything written.

The app reads history through `/api/v1/history/*` first and falls back to the RPC directly on any
error or after 6 s, so a sleeping Render instance never blocks S54/S58/P28/P52.

## Operations

- **Drug data reload** (041 dump, 105-style fixes): empty the cache, or wait 24 h. Redeploying the BE
  does not empty it. Render dashboard → `drfamilyoi-cache` → Suspend, then Resume (free plan, no
  persistence, so it comes back empty). Everything refills on the next reads.
- **Turn the cache off**: delete `REDIS_URL` from the service env. The code keeps working.
- **Remove entirely**: delete `REDIS_URL`, delete the Key Value instance, then (optional) drop the
  `spring-boot-starter-data-redis` dependency and `JsonCache` uses.
- Free plan: 25 MB. Directory pages are a few KB, `allkeys-lru` evicts the oldest when full.
