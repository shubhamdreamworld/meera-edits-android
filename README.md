# Meera Edits for Android

**A folder of clips in. A film, a Reel, a square post and a 4:5 post out. Nothing leaves the phone.**

Meera Edits for Android is the phone version of the owner's Windows app *Meera Edits*: a fully
offline, on-device automatic video editor. Point it at a folder of footage (or pick a few
videos) and it:

1. Puts the clips in the order they were shot (embedded recording time, then the timestamp in
   the file name, then the file time as a last resort).
2. Looks through every clip: sharpness (Laplacian variance), light (mean luma and clipping),
   contrast, movement (frame difference), steadiness (motion variance), loudness, speech
   presence and stand-out sounds.
3. Picks the **best moments** within the length you asked for, spread across your clips, or
   builds a **journey** with every clip represented in shooting order. Every kept clip carries
   plain reasons ("has speech", "steady", "well lit", "best of 3 similar takes") and a
   confidence bucket (strong / good / uncertain); every skipped clip says why it was left out.
4. Lets you **review, trim, reorder, remove, bring back and undo/redo** before anything is
   rendered, and asks "why not this one?" on any skipped clip to see what it lost on.
5. Renders a **full film** plus a **Reel (9:16)**, a **square post (1:1)** and a **4:5 post**,
   with cuts that start and finish in pauses rather than mid-word.
6. Adds **music made on the phone** (a peaceful generated bed, cut to its own beat for the
   Reel) or **your own song**, and turns it down when someone speaks.
7. Works with the **screen off** and **carries on after a stop** (foreground service with a
   progress notification; the journal in Room resumes an interrupted project at the clip or
   variant it had reached).
8. Saves to **Movies/Meera Edits** in the gallery through MediaStore and offers the share sheet.

Version 0.1.0 (versionCode 1), package `com.meera.edits`, minSdk 26, targetSdk 36.

## Privacy

**Nothing is uploaded. The app has no internet permission.** `INTERNET` and
`ACCESS_NETWORK_STATE` are explicitly removed in the manifest (`tools:node="remove"`), so no
library can quietly add them. There are no analytics, no network libraries and no model
downloads. Projects, feature series, thumbnails and the generated music live in the app's
private storage and its Room database; backups and device transfer are excluded.

## Permissions and why

| Permission | Why |
|---|---|
| `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC`, `FOREGROUND_SERVICE_MEDIA_PROCESSING` | Analysis and rendering run in a foreground service with a progress notification so the screen can be off (`mediaProcessing` type on Android 15+, `dataSync` before). |
| `POST_NOTIFICATIONS` | The progress notification with its Cancel action, and "your videos are ready". |
| `WAKE_LOCK` | Keeps the CPU awake while a render runs with the screen off. |
| `RECEIVE_BOOT_COMPLETED` | Merged in by WorkManager so the resume job survives a reboot and an interrupted project carries on. |

There is **no storage permission**. Clips come in through the system document picker
(`OpenDocumentTree` for a folder, `OpenMultipleDocuments` for files) with persistable read
grants, so a resumed render can still read them after the process was killed. Exports go
through MediaStore into `Movies/Meera Edits`, which needs no permission either.

## How it compares with the Windows app

Ported faithfully (the logic, in Kotlin, unit-tested):

- `metadata.js`: shooting-time order with metadata → file-name timestamp → file time.
- `analyzer.js` / `features.js`: frame statistics, window scoring, appeal with pool-relative
  ranks, garbage rejection, adaptive candidate windows with overlap, clip growth, trim to peak,
  best-of selection in four passes with fair-share and variety bonus, journey coverage, full
  journey, hook ordering, reasons, confidence buckets, `skipReason`s, "why not this one?".
- `vad.js`: the Silero range rules (thresholds, hysteresis, minimum lengths, padding) driving a
  model-free speech heuristic (energy, voice band, zero crossings, harmonicity, syllabic
  modulation).
- `speech-cuts.js`: both edges snapped to pauses (sentence vs clause tiers) within a budget.
- `beats.js` / `editor.js`: tempo fitted to the clips, exact beat grid, cut alignment, 60 s cap.
- `render.js`: ducking (lead 0.25 s, attack 0.3 s, release 0.9 s, floor 0.28 ≈ -11 dB), base
  volumes 0.16 / 0.12, fade in/out, variant geometry, saliency reframe (`reframe.js`).
- The generated bed is now a real composition (scale, chord progression, pads, arpeggio,
  reverb, optional beat pulses) rather than the four-oscillator drone.

Not yet ported in 0.1.0:

- The ONNX models: CLIP appeal / people / scene tags, whisper captions and talk mode, Silero
  VAD, faces, sound events, RNNoise, scene changes. The `Scorer` interface is the plug-in point
  (see `docs/ARCHITECTURE.md`); without a model the appeal formula renormalises over the
  technical signals.
- Captions, talk mode, search, two-camera clock sync, recap teaser, colour grade, stabilise,
  smart zoom, voice-over, chapter cards, WhatsApp size limit, queue/watch folder.
- Cross-fades between clips: Media3 Transformer has no transition, so clips are joined with
  hard cuts (the Windows "fast concat" path).
- Smart reframe uses saliency (edge + motion energy) only; the person-aware anchoring needs CLIP.

## Building

JDK 17, Gradle 8.14.3 wrapper, AGP 8.13.1, Kotlin 2.3.20, Media3 1.11.1 (see
`gradle/libs.versions.toml`). From the project folder:

```powershell
$env:JAVA_HOME = "C:\Program Files\Microsoft\jdk-17.0.20.8-hotspot"
.\gradlew clean assembleDebug testDebugUnitTest lintDebug assembleRelease --console=plain --max-workers=4
```

Release signing reads `keystore.properties` (git-ignored) for `keystore/release.jks` (alias
`MeeraEdits`). Signed APKs are copied to `release/` with a `.sha256`.

## Testing on a phone

Nothing in this repository has run on a device yet; the engine was verified with 56 JUnit
tests and the build (`lintDebug` reports 0 errors). On the phone, start with **Home → ⋮ → Self-test**: it generates a music
bed, encodes it to AAC with MediaCodec, renders a test video with Media3, renders two clipped
items into a 9:16 frame mixed with the music, renders the blurred-bars path, and verifies
each file with MediaMetadataRetriever. Then try a folder of 4-10 short clips with every output
on, lock the screen during analysis and render, and check `Movies/Meera Edits`.

## Licence

Meera Ventures' own code is under the MIT License (see LICENSE). Libraries it uses keep their own licences.
