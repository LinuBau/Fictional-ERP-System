# Music Distribution ERP System (Programmieren 3 – Gruppe 4)

A Java Swing desktop ERP prototype developed as a university group project (*Programmieren 3, Gruppe 4*). It models a music distributor selling tracks and albums in physical (CD, Vinyl) and digital (MP3) formats, with dedicated workflows for **Employees** (*Mitarbeiter*) and **Customers** (*Benutzer*).

![Core Class & Architecture Diagram](Programmieren%203%20Gruppe%204/image.png)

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

The application reads `Songs.csv`, `Changelogs.csv`, and `logindata.data` from the **current working directory**. Start it from inside `Programmieren 3 Gruppe 4/` so the bundled dataset loads automatically:

```bash
cd "Programmieren 3 Gruppe 4"
java -jar ../Programmieren_3_Gruppe_4.jar
```

If you launch the JAR from another directory and the catalog table is empty, sign in as an **Employee** and open `Programmieren 3 Gruppe 4/Songs.csv` via **File → Open** (`Datei → Öffnen`).

### Login Credentials

- **Employee (default)**: Username `mitarbeiter` / Password `mitarbeiter` (additional employees can be created via **Settings → Add Employee**).
- **Customer**: Click **Add New** (`Neu Hinzufügen`) on the login screen to register a new customer account and sign in.

### Building from Source

1. Open the `Programmieren 3 Gruppe 4/` directory in **Apache NetBeans** (or build with **Apache Ant** using `Build.xml`).
2. Main class: `programmieren.pkg3.gruppe.pkg4.Programmieren3Gruppe4` (launches `App_GUI.Gui.main`).

## Project Index

### Top-Level Files & Project Directory

| Path | Description |
| :--- | :--- |
| `Programmieren_3_Gruppe_4.jar` | Pre-built executable JAR |
| `Doku P3.txt` | Detailed German documentation (package/class descriptions & design notes) |
| `P3G4.vpp` | Visual Paradigm UML diagram project file |
| `LICENSE` | MIT License |
| `Programmieren 3 Gruppe 4/` | NetBeans/Ant project root (`Build.xml`, `manifest.mf`, `nbproject/`) |
| `Programmieren 3 Gruppe 4/Songs.csv` | Active 17-column sample music catalog (107 entries) |
| `Programmieren 3 Gruppe 4/Changelogs.csv` | Persisted catalog change log entries |
| `Programmieren 3 Gruppe 4/logindata.data` | Binary-serialized user/employee profiles and carts |
| `Programmieren 3 Gruppe 4/image.png` | Core class/architecture UML diagram |

### Source Packages (`Programmieren 3 Gruppe 4/src/`)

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

- **Technical Documentation**: See [`Doku P3.txt`](Doku%20P3.txt) (written in **German**) and [`P3G4.vpp`](P3G4.vpp) for UML diagrams.
- **License**: Licensed under the [MIT License](LICENSE).

## Project Status

This repository preserves a completed university course project (*Programmieren 3, Gruppe 4*). It serves as an academic archive and contains known bugs and rough edges from its original development.
