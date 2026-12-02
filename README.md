# MyProjectManagerService

An offline Android ledger and a matching web application for crop production, public transport, livestock and equipment services (including tractor tilling charged per acre). Revenue minus expenses is **recorded cash-basis profit**, not statutory or accrual profit. Only money actually received/paid is entered. No automatic receivables, depreciation, bank feeds, recurring payments or currency conversion.

## Repository layout

The parent folder contains three independent local Git repositories:

```text
ProjectManagerApp\
  MyProjectManagerAndroid\    Native Kotlin Android application and offline SQLite storage
  MyProjectManagerWeb\        React + TypeScript frontend
  MyProjectManagerService\    Java 21 Spring Boot backend, canonical contract and deployment
    docs\Project_Manager_Requirements_Public.docx
```

Keep `MyProjectManagerWeb` and `MyProjectManagerService` as siblings when building the combined Docker image. Each project has its own GitHub repository under `mathewsogada10`; container images are built locally, not published to a registry.

The Public requirements specification and product comparison are in [Project_Manager_Requirements_Public.docx](docs/Project_Manager_Requirements_Public.docx).

Backend packages are `models`, `repositories`, `services`, `controllers`, `config` and `utilities`. `docs\CONTRACT.md` defines the REST API, validation and exact cross-platform CSV/SQLite schema. The web and Android repositories contain platform-specific instructions.

## Start the complete web application (one image, one container)

Install Docker Desktop with Linux containers. In PowerShell:

```powershell
Set-Location Q:\src\mogada\ProjectManagerApp\MyProjectManagerService
docker compose up --build -d
docker compose ps
curl.exe --fail http://localhost:18080/api/auth/session
```

Open **http://localhost:18080**. First run asks you to create an owner account, workspace name, currency and timezone. There are no default passwords. Use a password of at least 12 characters (at most 72 UTF-8 bytes). Sign in after setup. Account passwords are BCrypt-hashed; HTTP sessions and CSRF protect financial API writes. One owner/workspace per installation is deliberate; financial data is never public.

The Docker build compiles React, runs backend tests/lint and packages the compiled static files inside the Spring Boot JAR. The runtime serves UI and API on **one port**; Node/Maven are not runtime requirements. It runs as a non-root user. The database is embedded H2 with exact decimal domain rules and persistent files in `/data`. H2 was chosen instead of a separate PostgreSQL container to satisfy the single-container deployment request. Android and portable transfer databases remain SQLite. No database server must be installed on the PC.

The named Docker volume `project-finance-data` stores financial records **and the owner account**. Replacing/restarting the container retains these records. An image is application code, not a backup of that volume. Never mount the live H2 database from two containers at once. Do not delete the volume unless intentionally deleting all saved data.

```powershell
docker compose logs --tail 100
docker compose restart
docker compose stop
docker compose start
```

Host port 18080 maps to container port 8080 and is bound to the local PC only. Set `$env:APP_PORT='another-free-port'` before `docker compose up` to change it (8080 was already in use on the development PC). For LAN/Internet use, place a TLS reverse proxy in front, configure secure cookies (`SERVER_SERVLET_SESSION_COOKIE_SECURE=true`), and restrict access; do not expose raw HTTP credentials. The app does not set up a public domain or TLS certificates for you.

## Forgotten password and recovery codes

New installations show **eight one-time recovery codes** immediately after setup. Download or copy them and confirm you have saved them before continuing to sign in. Existing owners should sign in, open **Settings > Account recovery**, enter their current password, and generate a set. Codes are shown only when issued; the server stores only SHA-256 hashes of cryptographically random 128-bit codes. Keep the downloaded text file private, preferably offline or in a password manager separate from the device. Anyone holding a code and the username can reset the password.

On the sign-in page choose **Forgot password?**, enter your username, one unused code, and a new password twice. The password policy is unchanged: at least 12 characters, at most 72 UTF-8 bytes. A successful reset consumes that code, expires existing web sessions, and leaves workspace/financial data unchanged. Continue to sign in with the new password. Other unused codes remain valid. Settings shows the number remaining; generating a new set immediately invalidates the entire previous set and requires the current password.

Recovery requires CSRF protection even when signed out. Invalid usernames/codes share a generic error. Five failed recovery attempts across this single-owner installation block further recovery attempts for 15 minutes; the throttle is persisted across restarts. Ordinary sign-in remains available. There is no email/SMS reset service or default/backdoor password. Existing installations are not silently assigned codes: enroll while you still know the password. Password hashes and recovery codes are excluded from CSV/SQLite financial transfers, Excel and PDF reports. A full private database backup includes hashed account/recovery state.

### Administrator fallback if no recovery code is available

An administrator with access to the Docker host and data volume can use the interactive command below. It changes only the existing owner's password, revokes all recovery codes, and preserves financial records. **Stop the normal application first**; never open its H2 volume from two processes. Use the same image, volume name and `APP_DATA_DIR` as the installation (the defaults below match this repository). Do not clear the database or re-run initial setup.

```powershell
Set-Location Q:\src\mogada\ProjectManagerApp\MyProjectManagerService
docker compose stop
if ($LASTEXITCODE -ne 0) { throw 'Stop failed; do not open the database from another container.' }
try {
    docker run --rm -it --mount type=volume,source=project-finance-data,target=/data project-finance:1.0 --reset-owner-password
    if ($LASTEXITCODE -ne 0) { throw 'Password reset did not complete successfully. Read the terminal error.' }
} finally {
    docker compose start
    if ($LASTEXITCODE -ne 0) { throw 'Application restart failed; run docker compose start and inspect its logs.' }
}
```

Type `RESET`, then enter/confirm the new password at the hidden prompts. Passwords are never accepted as command-line arguments, environment variables, or echoed input. Without an interactive terminal the command refuses before opening the database. For a local Java deployment, stop the normal process and run `java -jar .\target\my-project-manager-service-1.0.0.jar --reset-owner-password` from the same directory with the same `APP_DATA_DIR`, then restart the service. Afterward sign in and generate/save fresh recovery codes in Settings. Android remains an offline app without a separate app PIN; this mechanism applies only to the web owner account.

## Move to another PC without rebuilding

These commands preserve **application image + all data/account settings**. Run in PowerShell from this repository. Stop the application for a consistent database backup; a live copy of the H2 file is not a supported backup.

```powershell
New-Item -ItemType Directory -Force .\artifacts | Out-Null
$backup = (Resolve-Path .\artifacts).Path
docker compose stop
docker run --rm --mount type=volume,source=project-finance-data,target=/data,readonly --mount "type=bind,source=$backup,target=/backup" alpine:3.21 tar -czf /backup/project-finance-data.tgz -C /data .
if ($LASTEXITCODE -ne 0) { throw 'Data backup failed; do not use an incomplete archive.' }
docker compose start
docker image save --output .\artifacts\project-finance-1.0.tar project-finance:1.0
```

Copy the two archives to the new PC. With Docker installed, run from their folder:

```powershell
docker image load --input .\project-finance-1.0.tar
docker volume create project-finance-data
$backup = (Get-Location).Path
docker run --rm --mount type=volume,source=project-finance-data,target=/data --mount "type=bind,source=$backup,target=/backup,readonly" alpine:3.21 sh -c 'test -z "$(ls -A /data)" && tar -xzf /backup/project-finance-data.tgz -C /data'
if ($LASTEXITCODE -ne 0) { throw 'Restore failed or the target volume is not empty. Do not overwrite an existing workspace.' }
docker run -d --name project-finance --restart unless-stopped --stop-timeout 30 -p 127.0.0.1:18080:8080 --mount type=volume,source=project-finance-data,target=/data project-finance:1.0
curl.exe --retry 20 --retry-delay 3 --retry-connrefused --fail http://localhost:18080/api/auth/session
```

Open the same URL and use the same owner credentials. Only restore trusted backups of your own installation. Keep backups private. The restore helper refuses a nonempty volume. To move financial data to an already-running Android/web installation instead, use the app's validated transfer workflow; do not replace its live database.

A ready-to-load application image is also saved at `artifacts\project-finance-1.0.tar` in this repository. It contains the application only, not a financial workspace or owner account. It is a Linux/amd64 image for Docker's Linux-container mode; rebuild from source on a different CPU architecture if needed. Its SHA-256 checksum is in `artifacts\project-finance-1.0.sha256`.

## Financial workflow

1. Create a project: finite rice season, ongoing public service vehicle, dairy herd or tractor service. Leave end date blank for indefinite operations. Transport explicitly selects gross fares or owner remittances; do not record both for the same money.
2. Record revenues and expenses against the project/category. Equipment revenue supports manual received amount or quantity x rate (acre/hour/job). Exact decimal arithmetic and HALF_UP rounding are shared across platforms. Partial payments use manual cash received, not the full unpaid job price.
3. Filter by one/multiple projects, inclusive transaction dates, current project status, archive state, category, entry type and text. Financial views include archived projects by default; archiving must not remove historical profit. Totals cover all matching rows, not just the visible list page.
4. Set **From** and **Through** above the dashboard to the period you want to compare. The monthly line graph shows revenue, expenses and net profit, including zero-activity months and losses. The default is this month, so widen the dates to see a multi-month trend. Revenue, expense and profit checkboxes are independent; hiding a series never recalculates totals. Export the filtered records to real XLSX, or the selected monthly lines plus exact-value table to PDF.
5. In Settings choose System/Light/Dark. Currency cannot change after recording any financial entry, including deleted entries. Project dates do not lock financial records; explicitly confirm preparation costs/settlements outside those dates.

## Android <-> web financial transfers

Use **Transfers** to export a full CSV ZIP or portable SQLite file and import it on the other platform. These are unfiltered point-in-time transfers, not automatic sync. Both formats preserve IDs, relationships, exact decimals, dates, equipment quantities/rates, archived state and deletion tombstones. XLSX is a readable report, not a migration format.

The CSV ZIP contains `manifest.json`, `projects.csv`, `categories.csv` and `transactions.csv`. The portable SQLite schema has metadata plus three entity tables, each with a primary ID and canonical JSON payload. It intentionally does not depend on Android internal database tables. See `docs\CONTRACT.md` for exact headers and fields. Arbitrary pre-existing Android databases/Excel spreadsheets require an explicit adapter and are rejected rather than guessed.

Import validates and previews changes first. Every differing existing ID and incoming deletion needs an explicit Keep destination/Use incoming decision; device clocks never silently decide a conflict. A second identical import is a no-op. Missing records do not imply deletion. Commit is atomic; invalid files or incompatible conflict choices leave saved data unchanged. A foreign workspace may be adopted only by an installation with no projects/transactions and explicit confirmation (starter categories can be replaced). Owner credentials never travel in financial transfers.

For the same workspace, imports retain its current name/timezone rather than reverting settings from an older file; currency must still match. If an all-incoming projection would leave invalid relationships (for example deleting a project with extra receipts on the destination), the preview explicitly warns that totals cannot be projected and still offers conflict decisions. Keeping the destination parent can resolve that case; no records are silently discarded.

Limits: 25 MiB transfer file; 100 MiB expanded CSV total; 100,000 entity records; 1200 chart months. Unsafe ZIP paths, unknown schemas, SQLite triggers/views/virtual tables, dangling IDs and monetary inconsistencies are rejected with errors. Amounts fit DECIMAL(19,4) and currency precision (0-4 decimals); positive values only. Charts use approximate coordinates only for drawing, never for financial totals. XLSX values beyond Excel's 15 significant-digit precision are preserved as labelled exact decimal text.

## Development and validation

Java 21 and Maven 3.9+, or Docker:

```powershell
mvn test checkstyle:check
mvn spring-boot:run
# Or build/test without installing Maven:
$repo = (Get-Location).Path
docker run --rm --mount "type=bind,source=$repo,target=/workspace" --mount type=volume,source=project-manager-maven-cache,target=/root/.m2 -w /workspace maven:3.9.9-eclipse-temurin-21 mvn -B -ntp test checkstyle:check
```

For separate frontend development, start this backend on 8080, then follow `..\MyProjectManagerWeb\README.md` (Vite proxies `/api`). Local database location defaults to `data`; `APP_DATA_DIR` changes its folder. Do not commit generated databases, build outputs or secrets. No `.env` file is required. `scripts\Build-Image.ps1` builds the same production image using the correct sibling context.

The automated integration suite covers fixture totals/losses/zero months, quantity/rate rounding, status/archive/date filters, revisions, cash validation, both portable formats, tombstones, adoption, rollback, Excel/PDF validity, login and CSRF. Android device/emulator acceptance and installation steps are documented in the Android repository. This is a first release, not accounting/tax advice or a complete farm/fleet management suite.

A live HTTP acceptance test is also included. Point it **only at a fresh disposable test instance** (it refuses an installation that already has an owner). It creates synthetic records and a runtime-generated password, exercises the real session/CSRF flow, opens downloaded XLSX/SQLite files, tests repeat imports and signs out. It never uses or needs a real owner's credentials:

```powershell
# Start a disposable backend in a separate terminal, leaving your saved installation alone:
java -jar .\target\my-project-manager-service-1.0.0.jar --server.port=18081 '--spring.datasource.url=jdbc:h2:mem:live-smoke'
# In a second terminal:
python .\src\test\python\test_live_api.py
```

`FINANCE_TEST_URL` overrides the test origin and must be localhost. Stop the disposable Java process when finished. Cross-platform fixture files are generated by the JUnit `publishCrossPlatformContractFixtures` test in `target\interchange`; these are synthetic and are not application data.

For native Android export verification, run `CrossPlatformTransferTest` with `-DandroidFixtures=<folder>` containing the Android-generated `android.zip` and `android.sqlite` fixtures. The test compares every canonical field and round-trips both through both backend codecs. Without this explicit fixture path it is marked disabled, not claimed as executed.

`src\test\python\test_web_ui.py` uses Playwright and installed Edge by default (`FINANCE_BROWSER_CHANNEL` can change the browser channel). Install its declared Python requirements only if missing. It runs only against a fresh disposable combined-image installation at localhost:18082 by default and covers setup/login, equipment revenue, expenses, filters, graph checkboxes, downloads, theme persistence and repeat import. The optional `FINANCE_TEST_BACKUP=1` additionally exercises stopped-container archive/restore using the explicitly named `project-finance-browser-985d5793` / `project-finance-restore-985d5793` test resources and ports 18082/18083; never point that option at a real workspace. Test downloads/screenshots go under ignored `target\browser`.
