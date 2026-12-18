# ERP Workflow Framework & Legacy Music Distribution ERP

This repository contains:
1. **Phase 1 (Active): Stateless Transactional ERP Workflow Framework** — a modern Java 21 + PostgreSQL 16 web ERP framework with Virtual Threads, plain HTML5/CSS3 (zero client-side JS), 4-layer session/lock hardening, and a complete Music Distribution pilot module.
2. **Legacy University Archive** — the original Java 17 Swing desktop prototype (*Programmieren 3, Gruppe 4*) preserved under `legacy/`.

---

## Phase 1: Stateless Transactional ERP Workflow Framework

See [`docs/PHASE1_DESIGN.md`](docs/PHASE1_DESIGN.md) for the full architecture, security model, and database schema.

### Highlights

- **Java 21 Virtual Threads + Stateless Workflows**: Every HTTP action runs a stateless `Workflow<I, O>` with all inputs passed explicitly, backed by PostgreSQL 16 transactions (`HikariCP` + `Flyway`).
- **4-Layer Hardening**: Per-session `ConcurrencyGate` before DB pool leasing, single-transaction opaque `SHA-256` session lookup (`fw.sessions`) with session-bound CSRF tokens, `SET LOCAL lock_timeout` / `statement_timeout`, optimistic `version` locking, ascending `FOR UPDATE` row locks, and `pg_advisory_xact_lock` idempotency keys.
- **Plain HTML5 + CSS3 UI**: Server-rendered JTE templates with zero client-side JavaScript and runtime i18n (`de`, `en`, `fr`, `sv`).
- **100% FOSS Stack**: Eclipse Temurin / OpenJDK 21, PostgreSQL 16, Javalin 6 (Jetty 12), JTE, HikariCP, Flyway, Bouncy Castle Argon2id, Jackson, JUnit 5, ArchUnit, Testcontainers.

### Quickstart (Run the Live ERP Server)

#### 1. Start PostgreSQL 16 in Docker (WSL / Linux)

```bash
docker run -d --name erp-postgres \
  -e POSTGRES_DB=erp \
  -e POSTGRES_USER=erp \
  -e POSTGRES_PASSWORD=erp \
  -p 5432:5432 \
  postgres:16-alpine
```

#### 2. Start the ERP Web Server (with demo data & default employee)

**WSL / Linux:**
```bash
ERP_BOOTSTRAP_DEMO=true ./mvnw compile exec:java
```

**Windows PowerShell:**
```powershell
$env:ERP_BOOTSTRAP_DEMO="true"; .\mvnw.cmd compile exec:java
```

Open **[http://localhost:8080](http://localhost:8080)** in your browser:
- **Employee login**: `mitarbeiter` / `mitarbeiter123` (full catalog CRUD, CSV import, audit log)
- **Customer login**: Click **Register** to create a customer account, browse the catalog, add items to cart, checkout, and view invoices.

### Running Tests (Simple Commands by Stage)

Each test run writes an environment report to `target/test-env/latest-env.txt` showing the Java runtime, OS, and PostgreSQL backend (`Testcontainers Docker` or `Embedded Postgres`).

| Stage | WSL / Linux | Windows PowerShell | What it verifies |
| :--- | :--- | :--- | :--- |
| **All Stages** | `./mvnw test` | `.\mvnw.cmd test` | Full 40-test suite across all 4 stages |
| **Stage 1 — ArchUnit** | `./mvnw test -Parch` | `.\mvnw.cmd test -Parch` | Framework/pilot boundary & stateless workflow invariants |
| **Stage 2 — Unit** | `./mvnw test -Punit` | `.\mvnw.cmd test -Punit` | Core engine types, concurrency gate, Argon2id, i18n |
| **Stage 3 — DB & Rollback** | `./mvnw test -Pdb` | `.\mvnw.cmd test -Pdb` | Flyway migrations, auth/pilot workflows, idempotency, fault-injection rollback |
| **Stage 4 — E2E & Load** | `./mvnw test -Pload` | `.\mvnw.cmd test -Pload` | HTTP E2E flows, 500-VT flash-sale (0 oversell), 40-buyer deadlock test, 1,000-VT JFR pinning test |

---

## Legacy Archive: Music Distribution ERP System (Programmieren 3 – Gruppe 4)

A Java Swing desktop ERP prototype developed as a university group project (*Programmieren 3, Gruppe 4*). It models a music distributor selling tracks and albums in physical (CD, Vinyl) and digital (MP3) formats, with dedicated workflows for **Employees** (*Mitarbeiter*) and **Customers** (*Benutzer*).

![Core Class & Architecture Diagram](legacy/Programmieren%203%20Gruppe%204/image.png)

## Features

- **Role-Based Access**: Separate Employee and Customer views with tailored menus, toolbars, and table columns (IDs, shelf locations, and purchase prices are hidden from customers in the main catalog table).
- **Music Catalog Management (Employee)**: Add, edit, and delete catalog entries (`Musik`) including artist, album, song title, genre, MBID, CD/Vinyl shelf locations, retail and purchase prices, stock counts, and MP3 availability.
- **Search & Multi-Attribute Filtering**: Filter the catalog by title, album, artist, genre, media format toggles (CD / Vinyl / MP3), and minimum/maximum price range, with editable autocomplete combo boxes and a live hit counter.
- **Shopping Cart & Invoice Export (Customer)**: Add items with CD/Vinyl quantities and MP3 selection to a per-profile cart, adjust or remove cart items, place orders (reducing inventory), and export invoices as `.txt` files.
- **Change Log Tracking (Employee)**: Logs `ADD`, `UPDATE`, and `DELETE` catalog operations with timestamps and before/after states to `Changelogs.csv`, shown in a clickable history table.
- **YouTube Preview Lookup**: Opens a YouTube search query for the selected track in the system browser (*Reinhören* / *Listen*).
- **Runtime Localization (i18n)**: Switch the UI language on the fly between German (`de`), English (`en`), French (`fr`), and Swedish (`sv`).
- **Local File Persistence**: Stores catalog data in `Songs.csv`, change history in `Changelogs.csv`, and user/employee profiles in `logindata.data`.

## Tech Stack

- **Language**: Java 17 (`javac.source=17`, `javac.target=17`)
- **UI**: Java Swing / AWT
- **Build System**: Apache Ant / NetBeans (`Build.xml`, `nbproject/`)
- **Persistence**: Local CSV (`Songs.csv`, `Changelogs.csv`) and binary data streams (`logindata.data`)
- **Dependencies**: Standard JDK only (no external libraries)

## Getting Started

### Prerequisites

- **JDK / JRE 17** or newer

### Running the Pre-Built JAR

The application reads `Songs.csv`, `Changelogs.csv`, and `logindata.data` from the **current working directory**. Start it from inside `legacy/Programmieren 3 Gruppe 4/` so the bundled dataset loads automatically:

```bash
cd "legacy/Programmieren 3 Gruppe 4"
java -jar ../Programmieren_3_Gruppe_4.jar
```

If you launch the JAR from another directory and the catalog table is empty, sign in as an **Employee** and open `legacy/Programmieren 3 Gruppe 4/Songs.csv` via **File → Open** (`Datei → Öffnen`).

### Login Credentials

- **Employee (default)**: Username `mitarbeiter` / Password `mitarbeiter` (additional employees can be created via **Settings → Add Employee**).
- **Customer**: Click **Add New** (`Neu Hinzufügen`) on the login screen to register a new customer account and sign in.

### Building from Source

1. Open the `legacy/Programmieren 3 Gruppe 4/` directory in **Apache NetBeans** (or build with **Apache Ant** using `Build.xml`).
2. Main class: `programmieren.pkg3.gruppe.pkg4.Programmieren3Gruppe4` (launches `App_GUI.Gui.main`).

## Project Index

### Legacy Archive Files (`legacy/`)

| Path | Description |
| :--- | :--- |
| `legacy/Programmieren_3_Gruppe_4.jar` | Pre-built executable JAR |
| `legacy/Doku P3.txt` | Detailed German documentation (package/class descriptions & design notes) |
| `legacy/P3G4.vpp` | Visual Paradigm UML diagram project file |
| `LICENSE` | MIT License |
| `legacy/Programmieren 3 Gruppe 4/` | NetBeans/Ant project root (`Build.xml`, `manifest.mf`, `nbproject/`) |
| `legacy/Programmieren 3 Gruppe 4/Songs.csv` | Active 17-column sample music catalog (107 entries) |
| `legacy/Programmieren 3 Gruppe 4/Changelogs.csv` | Persisted catalog change log entries |
| `legacy/Programmieren 3 Gruppe 4/logindata.data` | Binary-serialized user/employee profiles and carts |
| `legacy/Programmieren 3 Gruppe 4/image.png` | Core class/architecture UML diagram |

### Legacy Source Packages (`legacy/Programmieren 3 Gruppe 4/src/`)

| Package | Purpose |
| :--- | :--- |
| `programmieren.pkg3.gruppe.pkg4` | Application entry point (`Programmieren3Gruppe4`) |
| `App_GUI` | Main catalog window (`Gui`) and login frame (`LoginGUi`) |
| `ActionListener` | Event handlers & modal dialogs (login, user/employee registration, add/edit/delete items, filtering, shopping cart, YouTube lookup, language switching, window close prompt) |
| `Actions` | Swing `AbstractAction` implementations (`FileOpenAction`, `FileSaveAction`, `FileSaveAsAction`) |
| `MenuBar` | Role-specific menu bars, menus, and items (`LoginMenuBar`, `BenutzerMenuBar`, `MitarbeiterMenuBar`, `FileMenu`, language submenu) |
| `ToolBar` | Role-specific toolbars (`BenutzerToolBar`, `MitarbeiterToolBar`) |
| `Modele` | `AbstractTableModel` implementations (`MusikTableModel`, `ChangeLogTableModel`) |
| `GeschaftsObejekt` | Domain models (`Musik`, `MusikList`, `Profil`, `ProfilList`, `ChangeLogEntry`) |
| `Traversierung` | In-memory multi-attribute catalog index & changelog manager (`MusikMap`) |
| `SaveData_ReadData` | CSV & binary DAOs (`AbstractDAO`, `AbstractCsvDAO`, `MusikDAO`, `MusikListDAO`, `MusikCsvDAO`, `MusikCsvListDAO`, `ProfilDAO`, `ProfilListDAO`, `ChangeLogCsvDAO`) and invoice `.txt` exporter (`TextWriting`) |
| `I18NPropertiesFiles` | Localization bundles (`Bundel.properties` [DE], `_en`, `_fr`, `_sv`) |
| `icons` | `.gif` icons used in menus |

## Documentation & License

- **Technical Documentation**: See [`legacy/Doku P3.txt`](legacy/Doku%20P3.txt) (written in **German**) and [`legacy/P3G4.vpp`](legacy/P3G4.vpp) for UML diagrams.
- **License**: Licensed under the [MIT License](LICENSE).

## Project Status

This repository preserves a completed university course project (*Programmieren 3, Gruppe 4*). It serves as an academic archive and contains known bugs and rough edges from its original development.
