#!/bin/sh
set -eu
umask 077
base=/opt/my-life/calendar-backups/bookkeeping-daily
mkdir -p "$base"
chmod 700 "$base"
stamp=$(date +%Y%m%d-%H%M%S)
cd /opt/my-life/calendar-cloud-trial/deploy
# The new schema shares the existing MySQL instance; only its data is exported.
docker compose --env-file .env -f compose.yml exec -T mysql sh -c 'export MYSQL_PWD="$MYSQL_ROOT_PASSWORD"; exec mysqldump --default-character-set=utf8mb4 -uroot --single-transaction --no-tablespaces --set-gtid-purged=OFF miji_bookkeeping' > "$base/bookkeeping-$stamp.sql.tmp"
test -s "$base/bookkeeping-$stamp.sql.tmp"
mv "$base/bookkeeping-$stamp.sql.tmp" "$base/bookkeeping-$stamp.sql"
find "$base" -maxdepth 1 -type f -name 'bookkeeping-*.sql' -mtime +13 -delete
printf 'BOOKKEEPING_BACKUP_OK %s\n' "$stamp"
