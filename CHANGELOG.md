# Changelog

## 0.1.0 (versionCode 1) — 30 October 2026

First Android version of Meera Edits.

- Pick a folder or several videos through the system document picker (no storage permission).
- Clips sorted by recorded time (metadata, file-name timestamp, file time).
- On-device analysis: sharpness, light, contrast, movement, steadiness, loudness, speech
  presence (heuristic VAD), stand-out sounds; perceptual-hash clusters of similar takes.
- Best-moments or journey selection with target length (auto / 1 / 2 / 5 min / full journey),
  reasons and confidence per clip, skip reasons for the rest, "why not this one?" comparison.
- Review timeline: trim (two-handle slider), reorder by drag, remove, add back, undo/redo.
- Four outputs: full film (dominant orientation, 1080p), Reel 9:16, square 1:1, portrait 4:5;
  Reel-shaped cuts use 2-4 s beats, hook first, cut to the music's beat.
- Clips of another shape: fill the frame (saliency-placed crop) or blurred bars.
- Music made on the phone (deterministic generated bed) or your own song, quieter when someone
  speaks (lead 0.25 s, attack 0.3 s, release 0.9 s, about -11 dB), fades in and out.
- Cuts land in pauses, not mid-word (sentence / clause tiers, length budget).
- Foreground service with progress notification and Cancel; WorkManager resume job; the
  project journal resumes at the clip or variant reached after a stop or process death.
- Exports to Movies/Meera Edits via MediaStore, verified with MediaMetadataRetriever; share sheet.
- Self-test screen for the hardware paths (AAC encode, Media3 render, blur, verification).
- English and Hindi. Material 3, dynamic colour, light/dark, edge-to-edge.
- No INTERNET permission; no analytics; no network libraries; no model downloads.
