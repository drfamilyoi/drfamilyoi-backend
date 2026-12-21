# CI/CD Setup (`drfamilyoi-backend`)

GitHub Actions handles build/test verification, Docker image smoke testing, Render deployment triggers, and manual Gemini AI evaluations.

## Workflows

| Workflow | File | Triggers | Purpose |
|---|---|---|---|
| **CI** | `.github/workflows/ci.yml` | PRs to `dev`/`main`, `workflow_dispatch`, `workflow_call` | Runs `./mvnw -B verify` on Java 21 (Temurin), uploads Surefire test reports, builds `Dockerfile`, and smoke-tests `GET /health` in Docker. |
| **CD** | `.github/workflows/cd.yml` | Push to `dev`/`main`, `workflow_dispatch` | Calls `ci.yml`, then triggers Render deployment for `dev` (`dev` branch) or `production` (`main` branch). |
| **AI Evals** | `.github/workflows/ai-evals.yml` | `workflow_dispatch` only | Runs billed real-Gemini evaluations via `./mvnw -B test -Pevals` with optional `category` (`EVAL_CATEGORY`) and `runs` (`EVAL_RUNS`). |
| **Dependabot** | `.github/dependabot.yml` | Weekly schedule | Opens weekly dependency update PRs targeting `dev` for `maven` and `github-actions`. |

## GitHub Environments & Secrets

Create two GitHub Environments under **Settings → Environments**: `dev` and `production`.

### Environment Secrets (`dev` and `production`)

| Secret | Required | Description |
|---|---|---|
| `RENDER_DEPLOY_HOOK_URL` | Required for deploy | Render Deploy Hook URL for that service. On push events, missing secrets skip deploy with a warning; on manual `workflow_dispatch`, the job fails. |
| `RENDER_SERVICE_URL` | Optional | Public service base URL (e.g., `https://drfamilyoi-backend.onrender.com`). When set, `.github/scripts/render-deploy.sh` polls `GET /health` for `{"ok":true}` after triggering the deploy hook. |

### Repository Secrets & Variables (for AI Evals)

| Name | Type | Description |
|---|---|---|
| `GEMINI_API_KEY` | Secret | Non-production paid Gemini API key used by `ai-evals.yml`. |
| `GEMINI_MODEL` | Variable (optional) | Overrides the default model (`gemini-4-hydrogen` in `application.yaml`). |

## Render Configuration

Once `RENDER_DEPLOY_HOOK_URL` is configured in GitHub Environments:
1. Open the Render service **Settings → Build & Deploy**.
2. Set **Auto-Deploy** to **No** so Render deploys only after `CD` passes `ci.yml` (`build-and-test` + `docker-smoke`).

## Recommended Branch Protection

Configure branch protection rules for `dev` and `main`:
- Require a pull request before merging.
- Require status checks to pass before merging: `build-and-test` and `docker-smoke`.
- Disallow force pushes.
