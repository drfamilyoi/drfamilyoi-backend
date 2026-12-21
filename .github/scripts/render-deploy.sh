#!/usr/bin/env bash
set -euo pipefail

target_env="${TARGET_ENV:?TARGET_ENV is required}"
event_name="${EVENT_NAME:-unknown}"
deploy_hook_url="${RENDER_DEPLOY_HOOK_URL:-}"
service_url="${RENDER_SERVICE_URL:-}"

write_summary() {
  if [[ -n "${GITHUB_STEP_SUMMARY:-}" ]]; then
    printf '%s\n' "$1" >> "$GITHUB_STEP_SUMMARY"
  fi
}

if [[ -z "$deploy_hook_url" ]]; then
  if [[ "$event_name" == "workflow_dispatch" ]]; then
    echo "::error::RENDER_DEPLOY_HOOK_URL secret is not configured for environment '${target_env}'."
    exit 1
  fi

  echo "::warning::Skipping Render deploy for '${target_env}': RENDER_DEPLOY_HOOK_URL secret is not configured."
  write_summary "### Render Deploy (${target_env})"
  write_summary "- **Status:** Skipped (\`RENDER_DEPLOY_HOOK_URL\` secret not configured in the \`${target_env}\` GitHub Environment)."
  write_summary "- **Next step:** Configure \`RENDER_DEPLOY_HOOK_URL\` (and optionally \`RENDER_SERVICE_URL\`) under **Settings → Environments → ${target_env}**, and disable Auto-Deploy on Render."
  exit 0
fi

echo "Triggering Render deploy hook for environment '${target_env}'..."
curl -fsS --retry 3 --retry-delay 5 -X POST "$deploy_hook_url" >/dev/null
echo "Render deploy hook accepted for '${target_env}'."

if [[ -n "$service_url" ]]; then
  service_url="${service_url%/}"
  health_url="${service_url}/health"
  echo "Waiting 30s before polling ${health_url}..."
  sleep 30

  for attempt in $(seq 1 30); do
    body=$(curl -fsS --max-time 10 "$health_url" 2>/dev/null || true)
    if [[ "$body" == *'"ok":true'* ]]; then
      echo "Health check passed on attempt ${attempt}: ${body}"
      write_summary "- **Deploy (${target_env}):** Triggered and verified healthy at \`${health_url}\`."
      exit 0
    fi
    echo "Attempt ${attempt}/30: service not ready yet..."
    sleep 10
  done

  echo "::error::Health check failed for ${health_url}"
  write_summary "- **Deploy (${target_env}):** Triggered, but health check failed at \`${health_url}\`."
  exit 1
fi

write_summary "- **Deploy (${target_env}):** Triggered via Render deploy hook (\`RENDER_SERVICE_URL\` not set, skipped post-deploy health check)."
