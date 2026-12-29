#!/bin/sh
set -eu
if [ "$#" -lt 1 ] || [ "$#" -gt 2 ]; then
  echo 'Usage: sh scripts/restore-diary.sh INPUT_DIRECTORY [PREVIEW_DIGEST]' >&2
  exit 2
fi
input=$(cd "$1" && pwd -P)
shift
cd "$(dirname "$0")/.."
docker compose run --rm --no-deps -T -v "$input:/restore:ro" \
  -e RESTORE_OWNER --entrypoint java diary-server \
  -Dloader.main=wy.diary.server.restore.RestoreCli \
  -cp target/diary-server-0.0.1-SNAPSHOT.jar \
  org.springframework.boot.loader.PropertiesLauncher /restore "$@"
