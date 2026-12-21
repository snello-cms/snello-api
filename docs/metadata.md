# Metadata

`Metadata` describe a logical resource in the system (for example `brands`, `users`, `orders`) and define how SNELLO must manage it in terms of API behavior, queries, and data structure.

## Role in the System

A metadata entry represents the configuration of a table/entity:

- table name (`table_name`)
- primary key (`table_key`)
- fields shown in list or search
- conditions and sorting
- details used to create or manage the table

In code, the flat model is [`Metadata`](../snello-core/src/main/java/io/snello/model/Metadata.java); REST also exposes facet views via datalist (`identity` / `query` / `ui` / `ai`).

## Main Fields

- `uuid`: unique metadata identifier
- `table_name`: table/resource name (required)
- `table_key`: table key field (required)
- `table_key_type`: key type (`uuid` | `slug` | `autoincrement` | `userdefined`) — see [Table key types](#table-key-types)
- `table_key_addition`: for `slug`, the source field name the slug is built from
- `description`: functional description (also used by AI tools when `ai_profile` allows)
- `select_fields`: field list used in select queries
- `search_fields`: field list used in search
- `order_by`: default ordering
- `creation_query`: optional raw SQL table creation query (otherwise derived from fields)
- `tab_groups`: tab/wizard group definition
- `metadata_group`: taxonomy string for SPA menu grouping (e.g. `Acquisti`, `Operatori`); not a Keycloak role group
- `icon`: icon associated with the resource
- `already_exist`: true if the table already exists and is not created by SNELLO
- `created`: true if the table was created by the system
- `api_access`: generic data API access mode: `public`, `personal`, `create_only`, or `admin_only`
- `username_field`: owner column for `personal` metadata; its value is matched to the JWT principal
- `ai_profile`: JSON profile (description, synonyms, `tool_visible`, …)
- `fields`: linked `FieldDefinition` list
- `conditions`: linked condition list

## Table key types

| `table_key_type` | CREATE TABLE key column | Notes |
|---|---|---|
| `uuid` | `VARCHAR(50) NOT NULL` | random UUID on create |
| `slug` | `VARCHAR(N)` sized to source field | `table_key_addition` must name the source field; `N` ≥ 50 and grows with the field (e.g. text → 200) |
| `autoincrement` | dialect serial / identity | |
| `userdefined` | no generated key column | key is one of the declared fields (`table_key` flag) |

Slug sizing is shared across PostgreSQL, H2, MySQL, and SQL Server (`ColumnSpecs.resolveKeyVarcharLength` / `SlugKeySizes` on 5.1.x). See also [Drafts](drafts.md), [Introspect](introspect.md) for existing tables (`already_exist`), and [Databases](databases.md) for `SNELLO_DB_KIND`.

## Public data API access modes

`api_access` controls the generic data API (`/api/{table}`), independently of the configuration API:

| `api_access` | Anonymous / regular users | Admin / Manager |
|---|---|---|
| `public` | Read only | Full access |
| `personal` | Read, create, update and delete only rows owned by their JWT principal | Full access |
| `create_only` | Create rows with `POST` only; no token is required. Reads, updates and deletes are denied. Use for public forms. | Full access |
| `admin_only` | No read or write access | Full access |

For `personal`, `username_field` names the row column containing the owner. The API sets it to the authenticated principal on create and update, filters list results by it, and checks it before fetch, update or delete. A missing owner field is rejected for new/updated personal metadata.

`api_access` is required when creating, updating, or importing metadata. The old `api_protected` flag is not used as a fallback; its database column remains only as the source for this one-time manual migration. Legacy metadata export files must also be updated to include `api_access` before import. Run the SQL before starting a version that requires `api_access`. If upgrading directly from a version that has not added the column, add it with the dialect-specific statement below first. The update maps old protected rows to `personal` and unprotected rows to `public`; review rows without an owner field and assign the intended mode before deployment.

```sql
-- PostgreSQL
ALTER TABLE metadatas ADD COLUMN IF NOT EXISTS api_access varchar(50);
UPDATE metadatas
SET api_access = CASE WHEN api_protected THEN 'personal' ELSE 'public' END
WHERE api_access IS NULL;
```

```sql
-- MySQL (run ALTER only if the column does not already exist)
ALTER TABLE metadatas ADD COLUMN api_access varchar(50) NULL;
UPDATE metadatas
SET api_access = CASE WHEN api_protected = TRUE THEN 'personal' ELSE 'public' END
WHERE api_access IS NULL;
```

```sql
-- SQL Server
IF COL_LENGTH('metadatas', 'api_access') IS NULL
    ALTER TABLE metadatas ADD api_access nvarchar(50) NULL;
UPDATE metadatas
SET api_access = CASE WHEN api_protected = 1 THEN 'personal' ELSE 'public' END
WHERE api_access IS NULL;
```

```sql
-- H2
ALTER TABLE metadatas ADD COLUMN IF NOT EXISTS api_access varchar(50);
UPDATE metadatas
SET api_access = CASE WHEN api_protected = TRUE THEN 'personal' ELSE 'public' END
WHERE api_access IS NULL;
```

Check for protected rows that still need an owner field:

```sql
SELECT table_name
FROM metadatas
WHERE api_access = 'personal'
  AND (username_field IS NULL OR TRIM(username_field) = '');
```

### Protected Metadata Example

Example metadata configuration for an owner-protected resource:

```json
{
  "table_name": "user_actions",
  "table_key": "uuid",
  "description": "Track user interactions",
  "api_access": "personal",
  "username_field": "action_username",
  "select_fields": "uuid,action_username,action_name,data_table_name,data_table_key,creation_date",
  "search_fields": "action_username,data_table_name,data_table_key"
}
```

### Request vs Persisted Value

Assume authenticated principal is `snello@snello.io`.

| Scenario | JSON request value for `action_username` | Persisted value (`action_username`) |
|---|---|---|
| Non-admin/manager user, matching value | `snello@snello.io` | `snello@snello.io` |
| Non-admin/manager user, different value | `other.user@example.com` | `snello@snello.io` |
| Admin/Manager user | `other.user@example.com` | not forced by owner filter in this layer |

For non-admin/manager users, owner is enforced from the token principal in personal metadata flows.

## Endpoint API

Metadata base path:

- `GET /api/metadatas`
- `GET /api/metadatas/{uuid}`
- `POST /api/metadatas`
- `PUT /api/metadatas/{uuid}`
- `DELETE /api/metadatas/{uuid}`

Additional table actions (DDL: `POST`, role **Admin** only — every `GET` on `/api/*` is public, so these used to
let anyone create, drop or empty tables):

- `POST /api/metadatas/{uuid}/create`
- `POST /api/metadatas/{uuid}/delete` (drops the table)
- `POST /api/metadatas/{uuid}/truncate`

Writes to the configuration resources (`metadatas`, `fielddefinitions`, `conditions`, `actions`, `selectqueries`,
`links`, AI projects / skills / tools / cards / service accounts) require **Admin** or **Manager**; reading them is
open. Data rows (`/api/{table}`) keep the `User` role and row-level security.

Import sets `created` from whether the table exists in the target database (not from the exported value).

## Row validation

`POST` / `PUT /api/{table}` check the row against its field definitions: `mandatory` fields must be present and not
blank on create (on update they may be omitted, not blanked), and a `select` value must be one of its `options`.
Violations, values of the wrong type (e.g. an invalid date) and constraint errors answer `400`; a duplicate key `409`.

Related datalist endpoints:

- `GET /api/datalist/metadata/{name}` → flat `Metadata` (Snello 5 / SPA contract)
- `GET /api/datalist/metadata/{name}/fielddefinitions` → flat `FieldDefinition[]`
- `GET /api/datalist/metadata/{name}/model` → `EntityModel` facets (`identity` / `query` / `ui` / `ai`)
- `GET /api/datalist/metadata/{name}/fieldmodels` → `FieldModel[]` (nested facets)
- `GET /api/datalist/metadata/{name}/fields/ui`
- `GET /api/datalist/metadata/{name}/fields/query`
- `GET /api/datalist/metadata/{name}/fields/ai`
- `GET /api/datalist/metadata/{name}/ui` / `…/ai`

Export / import (metadata + fielddefinitions, not row data):

- `POST /api/metadatas/export`
- `POST /api/metadatas/import`

Admin CRUD on `/api/metadatas` remains flat (table columns). For row backup see [Backup](backup.md).

## Example Payload (datalist facet)

```json
{
  "identity": {
    "uuid": "...",
    "table_name": "brands",
    "already_exist": false,
    "created": true
  },
  "query": {
    "table_key_type": "varchar(255)",
    "select_fields": "uuid,name",
    "order_by": "name asc",
    "api_access": "public"
  },
  "ui": {
    "icon": "fa fa-tag",
    "search_fields": "name"
  },
  "ai": {
    "description": "Brand catalog"
  }
}
```

## Guidelines

- Avoid reserved names for `table_name` (service-side validation).
- Always define `table_key` consistently with field definitions.
- Use `already_exist=true` when the table is managed externally.
- Use `created=true` only after actual table creation (`/create`).
