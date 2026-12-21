#!/bin/sh
set -e

ARCHIVE="/tmp/backup_04_04_2026.backup.sql"

echo "[postgres-init] Restoring dump from ${ARCHIVE}"
pg_restore \
  --no-owner \
  --no-privileges \
  --clean \
  --if-exists \
  --verbose \
  -U "${POSTGRES_USER}" \
  -d "${POSTGRES_DB}" \
  "${ARCHIVE}"

echo "[postgres-init] Restore completed"

psql -v ON_ERROR_STOP=1 -U "${POSTGRES_USER}" -d "${POSTGRES_DB}" <<'SQL'
ALTER TABLE metadatas ADD COLUMN IF NOT EXISTS api_access varchar(50);
UPDATE metadatas
SET api_access = CASE WHEN api_protected THEN 'personal' ELSE 'public' END
WHERE api_access IS NULL;
SQL

echo "[postgres-init] Metadata API access modes migrated"
