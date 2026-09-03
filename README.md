<div align="center">

<img src="docs/banner.png" alt="Bintro" width="820">

**Bintro turns a card of unsorted rushes into scene-labelled folders — before the edit ever starts.**

Point it at a folder of raw clips and a screenplay. It transcribes every clip locally,
matches each one to the scene it belongs to, lets you correct anything it got wrong,
and exports the footage into folders your NLE can import straight away.

<br>

![Java 17](https://img.shields.io/badge/Java-17-white?style=flat-square&labelColor=121214&color=1f1f24)
![JavaFX](https://img.shields.io/badge/JavaFX-17.0.11-white?style=flat-square&labelColor=121214&color=1f1f24)
![Maven](https://img.shields.io/badge/build-Maven-white?style=flat-square&labelColor=121214&color=1f1f24)
![Platform](https://img.shields.io/badge/platform-macOS-white?style=flat-square&labelColor=121214&color=1f1f24)
![Runs offline](https://img.shields.io/badge/runs-100%25%20offline-4ea860?style=flat-square&labelColor=121214)
![Status](https://img.shields.io/badge/status-alpha%20v0.1-4a8fd4?style=flat-square&labelColor=121214)

</div>

<br>

## Why

The first hours of post are spent doing something no one enjoys: opening clip after clip,
working out which scene it belongs to, and dragging it into the right bin. On a feature it is
a day of an assistant's life. On a short it is the reason the edit starts late.

Bintro does that pass for you. It listens to the dialogue, reads the script, and puts each clip
where it belongs — then hands you a review table so you stay the one who decides.

Nothing is uploaded. Transcription and matching both run on your machine, against a local model
server. Rushes under NDA never leave the drive they arrived on.

<br>

## How it works

<div align="center">
<img src="docs/pipeline.png" alt="The Bintro pipeline: ingest, transcribe, match, review, export" width="900">
</div>

<br>

<!-- ─────────────────────────────────────────────────────────────
     SCREENSHOTS — drop PNGs into docs/screenshots/ with these
     exact names, then delete this comment wrapper to publish them.
       docs/screenshots/welcome.png   — the welcome / recents screen
       docs/screenshots/review.png    — main window: table + script + video
       docs/screenshots/export.png    — the completion card
     Shoot them at a consistent 16:10 window size.
─────────────────────────────────────────────────────────────── -->
<!--
## The app

<div align="center">
<img src="docs/screenshots/welcome.png" alt="Bintro welcome screen" width="900">
<br><br>
<img src="docs/screenshots/review.png" alt="Reviewing matches against the script" width="900">
<br><br>
<img src="docs/screenshots/export.png" alt="Export complete" width="900">
</div>

<br>
-->

## What it does

| | |
|---|---|
| **Local transcription** | `whisper.cpp` runs as a subprocess on your machine. No clip is uploaded, ever. |
| **Dialogue matching** | Qwen 2.5 maps each transcript to the scene whose dialogue it actually matches. |
| **Visual matching** | Clips with no usable dialogue get key frames pulled and read by Gemma against the scene action. |
| **Offline fallback** | If the model server is unreachable, a keyword-overlap matcher keeps the run going. |
| **Script beside the footage** | Final Draft `.fdx` and text-layer PDFs render in-app, with gutter bars marking matched scenes. |
| **Jump to the line** | Selecting a clip scrolls the script to the matched line of dialogue, not just the scene heading. |
| **Built-in player** | Scrub the clip against the page before you accept a match. |
| **Editable review table** | Change a scene number or an export name before anything is written to disk. |
| **Non-destructive export** | Clips are copied, never moved, and `rename_log.csv` records every original and its new name. |
| **Projects** | Save the session as a `.bintro` file and pick it up later; recents on the welcome screen. |
| **Dark throughout** | One consistent dark UI — setup, workspace, loader and completion card all match. |

<br>

## Getting started

### Requirements

- **JDK 17** or newer
- **[whisper.cpp](https://github.com/ggerganov/whisper.cpp)** — compiled binary and a model file
- **A local OpenAI-compatible model server** — [Msty](https://msty.app), [Ollama](https://ollama.com), or anything that speaks the same API, serving a text model and a vision model

Maven is not required: the repo ships the Maven wrapper.

### Install

```bash
git clone https://github.com/thejoeflynn/Bintro.git
cd Bintro
cp config.properties.example config.properties
```

Build whisper.cpp and put the binary and model where `config.properties` expects them:

```
whisper/
├── whisper                       # compiled whisper.cpp binary
└── models/
    └── ggml-base.en.bin          # download from the whisper.cpp repo
```

Then pull the two models your server needs — with Ollama, for example:

```bash
ollama pull qwen2.5
ollama pull gemma3:4b     # any vision-capable model; set the name in config.properties
```

### Run

```bash
./mvnw javafx:run          # run the app
./mvnw test                # run the parser tests
./mvnw package             # build a fat JAR
```

<br>

## Configuration

Everything lives in `config.properties` (gitignored — copy it from `config.properties.example`).

| Key | Default | What it does |
|---|---|---|
| `ai.backend.url` | `http://localhost:11434/v1` | Your local OpenAI-compatible endpoint |
| `ai.match.model` | `qwen2.5` | Text model used for dialogue → scene matching |
| `ai.visual.model` | `gemma4` | Vision model used for frame → scene matching |
| `ai.visual.frames` | `4` | Key frames extracted per clip for visual matching |
| `whisper.binary.path` | `whisper/whisper` | Path to the whisper.cpp binary |
| `whisper.model.path` | `whisper/models/ggml-base.en.bin` | Path to the whisper model |
| `whisper.timeout.seconds` | `300` | Per-clip transcription timeout; a clip that exceeds it is killed and routed to visual matching, so one hung file can't stall a run |

<br>

## What you get out

```
Bintro_Output/
├── Scene_01/
│   ├── 01_001.mp4
│   └── 01_002.mp4
├── Scene_03/
│   └── 03_001.mxf
├── Unmatched/
│   └── Unmatched_001.mp4
└── rename_log.csv
```

`rename_log.csv` maps every original filename to its exported name, so the operation is
always reversible and always auditable.

<br>

## Architecture

```
src/main/java/com/bintro/
├── App.java                 JavaFX entry point, window navigation, theming
├── Config.java              static property loader
├── RecentProjects.java      Preferences-backed recents list
├── media/                   clip scanning, metadata, thumbnails      (JavaCV)
├── transcription/           whisper.cpp subprocess driver
├── parser/                  screenplay parsing + scene position index (PDFBox, FDX)
├── matching/                dialogue, visual and keyword-fallback matchers
├── project/                 .bintro save / open
├── export/                  copy, rename, CSV log
└── ui/                      controllers, script renderer, PDF viewer, video player
```

Stack: **Java 17** · **JavaFX 17.0.11** · **Maven** · **JavaCV 1.5.10** (FFmpeg) ·
**Apache PDFBox 3.0.5** · **whisper.cpp** · a local OpenAI-compatible model server.

<br>

## Status

Alpha, `v0.1.0`. It runs end to end and has been used on real footage, but it is
pre-release software and the matching quality depends heavily on the models you point it at.

On the way:

- **Slate detection** — read the clapperboard from the head of each clip and treat it as ground truth for naming
- A signed macOS build, and Windows packaging
- Broader script-format coverage

<br>

## License

Not yet licensed. All rights reserved until a license is added — if you want to use
or build on this, open an issue.

<br>

<div align="center">
<sub>Built by <a href="https://github.com/thejoeflynn">Joe Flynn</a></sub>
</div>
