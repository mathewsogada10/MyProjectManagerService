# Project Finance Manager v1 contract

This is the shared Android/web/backend contract. All three are separate sibling Git repositories. The requirements Word document in the parent directory is the product brief. No remote repositories or credentials are provisioned automatically.

## Data

Use UUID strings as identifiers, ISO local dates (`YYYY-MM-DD`), UTC audit instants, exact plain decimal strings for money, positive amounts, currency-valid fraction digits, and positive service quantities with at most four fraction digits. Never use binary floating point for ledger arithmetic. Final quantity-times-rate rounding is HALF_UP to currency precision. A workspace has one ISO currency and an IANA timezone; it cannot change currency after financial entries exist.

All entities have `recordId`, integer `revision` (initial 1), `createdAt`, `updatedAt`, nullable `deletedAt`. Deletion is a tombstone. Updates require the last revision and increment it. Payloads below include these common fields. New requests may omit recordId/audit fields; the service supplies them. Never count deleted entities/transactions. Archiving does not delete money.

- Workspace: `workspaceId`, `name`, `currency`, `timezone`.
- Project: `projectType` (`CROP`, `TRANSPORT`, `LIVESTOCK`, `EQUIPMENT_SERVICES`), `title`, `description` (empty allowed), nullable `reference`, `startDate`, nullable `endDate`, nullable `archivedAt`, nullable `transportRecordingBasis` (`GROSS_FARES`, `OWNER_REMITTANCE`). endDate >= startDate. Dates do not lock financial records. Entries outside operating dates need explicit `confirmOutsidePeriod: true` in save requests (not a stored field). New entries require an unarchived, live project.
- Category: `name`, `entryType` (`REVENUE` or `EXPENSE`), `active` boolean.
- Transaction: `projectId`, `type` (`REVENUE` or `EXPENSE`), `transactionDate`, `title`, `categoryId`, `amount`, `currency`, nullable `reference`, nullable `notes`, nullable `quantity`, `unit`, `unitRate`. Service quantities are all present together, only for EQUIPMENT_SERVICES revenue, with units `ACRE`, `HOUR`, `JOB`. In manual mode all three are null. Calculated amount must equal the rounded product. Only actual received/paid money is recorded; reject future transaction dates. No receivables, recurring entries, depreciation or implicit currency conversion.

Transport requires choosing gross fares or owner remittances; never double count both. A change of basis on an existing project requires an explicit confirmation and a dated note retained in the description. Titles are required (max 200); notes/description max 4000, references max 200. Exact values fit DECIMAL(19,4); reject overflow, unsupported currency precision (>4), zero or negative amounts. Sum using arbitrary-precision decimals, with an explicit range error on overflow.

## REST /api

The web is same-origin in production. Development Vite proxies `/api` to port 8080. JSON errors have `{message}` and an appropriate 400/401/403/404/409/413 status, never success-shaped fallbacks. One authenticated owner per installation/workspace; no public financial data.

- `GET /api/auth/session` (public): `{authenticated, setupRequired, csrfToken, csrfHeaderName, username?}`. Mutations use the supplied CSRF header. Refetch this after login/logout.
- `POST /api/setup` (public, CSRF, only once): JSON `{username,password,name,currency,timezone}` (password min 12 characters, max 72 UTF-8 bytes). Atomically creates workspace + owner + starter categories + eight recovery codes; returns 201 `{username,codes:[string]}`. Display/download codes once and require saved acknowledgement; does not log in. Codes are grouped, case-insensitive 128-bit random tokens, stored only as SHA-256 hashes.
- `POST /api/auth/login`: URL-encoded username/password, CSRF header. Success 204; failure 401.
- `POST /api/auth/logout`: CSRF header; success 204.
- `GET /api/auth/recovery-codes` (authenticated): `{remainingCodes:number}`. Never returns existing codes/hashes.
- `POST /api/auth/recovery-codes` (authenticated, CSRF): `{currentPassword}`. Verifies the current password and atomically revokes all previous codes and issues eight new ones; returns `{username,codes:[string]}` once. Incorrect password returns 400 and changes nothing. Existing owners can enroll through this endpoint.
- `POST /api/auth/recover` (public, CSRF): `{username,recoveryCode,newPassword}`. Validates the same password policy, atomically consumes one unused code and replaces the password; returns 204, expires existing owner sessions and invalidates the request session. Refetch `/auth/session` for fresh CSRF before signing in. The other unused codes remain valid. Unknown user, malformed/wrong/used code share generic 400; five failed attempts trigger a persisted installation-wide 15-minute recovery lock (429). Password-policy failure does not consume a code. Ordinary login is not locked. The offline administrator command revokes all codes, not financial data; see README. No account/recovery state is exported/imported through financial transfers.
- `GET /api/data`: `{workspace,projects,categories,transactions}`, including archived projects but excluding tombstones. This snapshot supports selectors and editing.
- `PUT /api/workspace`: `{name,currency,timezone}`. Currency locked once ANY transaction (including tombstones) exists.
- `POST /api/projects`, `PUT /api/projects/{recordId}`, `DELETE /api/projects/{recordId}?revision=N`: JSON entity on create/update. Do not delete a project with any linked records; archive it. Transport basis change uses `confirmBasisChange:true` plus `basisChangeNote`.
- `POST /api/categories`, `PUT /api/categories/{recordId}`: JSON entity. Deactivate referenced categories rather than delete. Existing category entryType cannot change if referenced.
- `POST /api/transactions`, `PUT /api/transactions/{recordId}`, `DELETE /api/transactions/{recordId}?revision=N`: entity on create/update; delete is a tombstone. Revision conflicts return 409.
- `GET /api/report`: `{transactions,count,revenue,expenses,netProfit,months:[{month,revenue,expenses,netProfit}]}`. All numbers representing money are decimal strings. Query fields below are shared with exports.
- `GET /api/exports/xlsx`: a real workbook (Summary, Revenue, Expenses), all matching rows and totals, exact text for amounts outside safe Excel numeric precision, never formulas from free text.
- `GET /api/exports/pdf?series=revenue,expenses,netProfit`: filtered chart and monthly table PDF, visible series respected; empty series rejected. Summary still includes all metrics.
- `GET /api/transfers/export?format=csv|sqlite`: full, unfiltered transfer including tombstones.
- `POST /api/transfers/preview`: multipart `file`; returns `{rows:[{entity,recordId,title,action}],counts:{new,identical,conflict,deleted},workspaceConflict,canAdopt,workspace,projected:{revenue,expenses,netProfit}|null,projectedWarning:string|null}`. Actions are `NEW`, `IDENTICAL`, `CONFLICT`, `DELETE`. Entity is `projects`, `categories` or `transactions`. If the assumed all-INCOMING merge is invalid (for example deleting a project with extra destination transactions), still present the conflicts, set projected=null and explain the invalid projection in projectedWarning. Never substitute zero totals or block the user's opportunity to choose Keep destination. Final chosen state is always validated atomically.
- `POST /api/transfers/import`: multipart `file`, `choices` JSON object mapping `entity:recordId` to `KEEP` or `INCOMING`, `adoptWorkspace` true/false. Every CONFLICT/DELETE needs a choice. Validate the complete chosen state, then commit atomically. Returns `{created,unchanged,updated,deleted}`. For the preview, project the totals using the incoming version of conflicts, explicitly labelled as such in the UI.

Report query: `from`, `to` inclusive financial dates; comma-separated `projectIds`; `status` = ALL / PLANNED / ACTIVE / ONGOING / ENDED; `archive` = ALL / UNARCHIVED / ARCHIVED; `categoryId`; `search` (case-insensitive title/notes/reference); `type` = ALL / REVENUE / EXPENSE. Absent dates mean full recorded lifetime, never clip to project dates. UI default: current month, all projects/status/archive states. Status is evaluated at today in workspace timezone: PLANNED before start; ENDED after end; ACTIVE includes ongoing; ONGOING is active and endDate null. Financial directory archive default is ALL; project directory default UNARCHIVED. Filters combine with AND. Months are chronological including zero months and partial boundary months. With no dates/records, use current month. Avoid unbounded chart allocations: reject ranges >1200 months with a clear error. Lists paginate/sort client-side but totals cover the whole result.

## Portable transfer schema version 1

This is a transfer database, not an instruction to overwrite the live store. Both formats carry the same canonical JSON fields and stable IDs.

Manifest: `{schemaVersion:1,exportId,workspaceId,name,currency,timezone,exportedAt,platform,amountRepresentation:"decimal-string",counts:{projects,categories,transactions}}`.

CSV ZIP: exactly `manifest.json`, `projects.csv`, `categories.csv`, `transactions.csv`. CSV UTF-8 RFC4180; explicit headers are the common fields followed by the entity fields listed below. Null is empty; booleans `true`/`false`; revisions integer. An empty nullable reference/notes is normalized to null, whereas empty project description stays empty. Newlines/commas/quotes must round-trip. Canonical field order:

```
common: recordId,revision,createdAt,updatedAt,deletedAt
projects: projectType,title,description,reference,startDate,endDate,archivedAt,transportRecordingBasis
categories: name,entryType,active
transactions: projectId,type,transactionDate,title,categoryId,amount,currency,reference,notes,quantity,unit,unitRate
```

Portable SQLite: `PRAGMA user_version=1`; `metadata(key TEXT PRIMARY KEY,value TEXT NOT NULL)` with `key='manifest'` storing manifest JSON; each entity table (`projects`,`categories`,`transactions`) has `recordId TEXT PRIMARY KEY,payload TEXT NOT NULL`. Payload is the canonical entity JSON, so every domain field is preserved with exact decimal strings. This deliberately isolates Android Room/live-store internals from the transfer contract. SQLite `json_extract(payload,'$.amount')` can inspect values without application software.

Reject unsupported versions, duplicates, unknown/missing headers/tables/files, invalid dates/decimals/UUIDs, invalid links/category types, corrupt databases, unsafe ZIP paths, oversized files (25 MiB compressed; 100 MiB expanded total; at most 100,000 rows total). Do not execute incoming database schema/triggers or load extensions: read only known tables in read-only mode, validate expected table structures and reject views/triggers/virtual tables. Export no credentials/settings unrelated to financial data.

Compare canonical entities ignoring JSON key order, not file row order. ID+identical payload is a no-op; ID+different payload is a conflict regardless of timestamps/revision. A missing ID is new, except a tombstone is DELETE. Absence is never deletion. New tombstones may be imported explicitly; existing live data is never removed without a choice. KEEP preserves destination; INCOMING copies exactly and never silently resurrects a tombstone. If workspace IDs differ, adoption is possible only into an installation with no projects/transactions (starter categories may be replaced); otherwise reject and instruct a separate installation. Adoption requires explicit confirmation, imports manifest workspace metadata and never imports account credentials.

For the same workspaceId, preserve destination workspace name/timezone; reject currency mismatch but not timezone difference alone. An older transfer must not undo newer workspace settings. Only a different-ID adoption replaces workspace metadata. Validate the final chosen records against the destination's retained currency/timezone rules.

Validate dangling links across tombstones too; a live transaction cannot reference a deleted project/category. Re-imports are no-ops; both Android -> web -> Android and web -> Android -> web must preserve all fields, including quantity/unit/rate and tombstones. Single owner only; backups/data remain private even though the requirements document is marked Public.
