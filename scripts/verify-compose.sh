#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "${BASH_SOURCE[0]}")/.."
umask 077
mkdir -p .local
scratch=$(mktemp -d .local/compose-ci.XXXXXXXX)
run_id=${scratch##*.}
project="creatorhub-ci-${run_id,,}"
export AUTH_KEY_DIRECTORY="$scratch/auth-keys"
export CREATORHUB_MEDIA_ENV_FILE=".local/compose-ci-$run_id.env"
export CREATORHUB_MEDIA_BUCKET=creatorhub-profile-media
compose=(docker compose --env-file "$scratch/compose.env" --project-name "$project")
stack_started=false

cleanup() {
  local status=$?
  if [[ "$stack_started" == true ]]; then
    if (( status != 0 )); then
      "${compose[@]}" ps --all || true
      "${compose[@]}" logs --no-color --tail 80 || true
    fi
    "${compose[@]}" down --volumes || status=1
  fi
  rm -f -- "$CREATORHUB_MEDIA_ENV_FILE" "$AUTH_KEY_DIRECTORY/private.pem" \
    "$AUTH_KEY_DIRECTORY/public.pem" "$scratch/compose.env" || status=1
  if [[ -d "$AUTH_KEY_DIRECTORY" ]]; then
    rmdir -- "$AUTH_KEY_DIRECTORY" || status=1
  fi
  rmdir -- "$scratch" || status=1
  exit "$status"
}
trap cleanup EXIT

# Give Compose an explicit environment file so it cannot load the developer's .env.
: > "$scratch/compose.env"
POSTGRES_PASSWORD=$(openssl rand -hex 24)
export POSTGRES_PASSWORD
java scripts/GenerateDevAuthKeys.java "$AUTH_KEY_DIRECTORY"
java scripts/GenerateDevMediaCredentials.java "$CREATORHUB_MEDIA_ENV_FILE"
if [[ "${GITHUB_ACTIONS:-}" == true ]]; then
  printf '::add-mask::%s\n' "$POSTGRES_PASSWORD"
  while IFS='=' read -r name value; do
    case "$name" in
      AWS_ACCESS_KEY_ID|AWS_SECRET_ACCESS_KEY) printf '::add-mask::%s\n' "$value" ;;
    esac
  done < "$CREATORHUB_MEDIA_ENV_FILE"
fi

# The private key is owner-readable. Match the runner's file ownership on Linux.
if [[ "$(uname -s)" == Linux ]]; then
  export CREATORHUB_BACKEND_USER="$(id -u):$(id -g)"
fi

"${compose[@]}" config --quiet
stack_started=true
echo "Starting isolated Compose project $project"
"${compose[@]}" up --build --wait --wait-timeout 180

frontend="http://127.0.0.1:${FRONTEND_PORT:-3000}"
backend="http://127.0.0.1:${BACKEND_PORT:-8080}"
mailpit="http://127.0.0.1:${MAILPIT_WEB_PORT:-8025}"
storage="http://127.0.0.1:${CREATORHUB_MEDIA_PORT:-9000}"
fetch=(curl --fail --silent --show-error --max-time 10)

page=$("${fetch[@]}" --retry 8 --retry-connrefused --retry-delay 1 "$frontend/")
[[ "$page" == *CreatorHub* ]]
for origin in "$backend" "$frontend"; do
  health=$("${fetch[@]}" "$origin/api/health")
  [[ "${health//[[:space:]]/}" == '{"status":"UP"}' ]]
done
"${fetch[@]}" --output /dev/null "$mailpit/api/v1/info"
anonymous_status=$(curl --silent --show-error --max-time 10 --output /dev/null \
  --write-out '%{http_code}' "$storage/$CREATORHUB_MEDIA_BUCKET?list-type=2")
[[ "$anonymous_status" == 403 ]]
echo "Compose readiness, backend and Nginx health, Mailpit, and private storage checks passed."
