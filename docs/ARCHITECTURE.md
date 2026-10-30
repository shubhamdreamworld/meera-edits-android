# Architecture

Single `:app` module, Hilt, Room, WorkManager, Navigation Compose with `@Serializable` routes.
Packages:

```
com.meera.edits
├── domain/        pure Kotlin, no Android imports, JUnit-tested
│   ├── model/     Clip, SourceVideo, SourceFeatures, Brief, EditConfig, enums
│   ├── analysis/  FrameStats (Laplacian, delta, aHash, saliency), Scoring, Scorer interface
│   ├── selection/ Candidates, Appeal, Selection (best/journey/full), Explain
│   ├── speech/    SpeechDetector (heuristic VAD + Silero range rules), SpeechSnap
│   ├── music/     MusicGenerator, Ducking, Beats
│   ├── render/    Variants (output sizes, crop NDC, reframe placement)
│   └── project/   ProjectStage + ProjectStateMachine, TimelineEditor (undo/redo), CutPlanner
├── data/
│   ├── db/        Room: ProjectEntity (journal), SourceEntity, OutputEntity
│   ├── media/     MetadataReader, FeatureExtractor (MMR frames), AudioDecoder (MediaCodec),
│   │              AacEncoder (MediaCodec+MediaMuxer), MediaStoreExporter (+ verify)
│   ├── repo/      ProjectRepository (all journal writes go through the state machine), FeatureStore (files)
│   └── prefs/     DataStore (notification prompt, last folder)
├── engine/        PipelineRunner (stage work), RenderEngine (Media3 Transformer), MusicTrackBuilder,
│                  PipelineService (foreground), PipelineNotifier
├── work/          ResumeWorker (HiltWorker), ResumeScheduler
└── ui/            home, brief, analysis, review, render, done, selftest (one ViewModel each)
```

## Pipeline

```
 pick folder / files ──► ProjectEntity(NEW) + SourceEntity×N
          │
   Brief confirmed ──► stage ANALYSING  (ResumeScheduler.startStage → PipelineService; ResumeWorker armed)
          │
          ▼  per source (resumable at the source: SourceEntity.analysed)
   MetadataReader ─► FeatureExtractor ─► features-<i>.json (FeatureStore)
   (duration, size,   frames every 0.5-2 s via MMR, scaled ~160 px, grey:
    rotation, time)   brightness/contrast/sharpness/motion/aHash/column+row energy
                      audio via MediaExtractor+MediaCodec → 16 kHz mono:
                      RMS/peak per 0.5 s, SpeechDetector ranges
          │
   Candidates.create ─► Candidates.score (windowVisual/windowAudio, Scorer list) ─► SourceEntity.candidatesJson
          │
   all sources done ─► CutPlanner.preparePool (clusters, rankWithinPool, Appeal)
                    ─► Selection.select (best | journey | full journey)
                    ─► SpeechSnap.snapTimeline ─► Explain.annotate + Explain.rejections
                    ─► ProjectEntity.timelineJson / rejectedJson, stage REVIEW
          │
   Review (TimelineEditor: trim/move/remove/addBack/undo/redo; persisted on every edit)
          │
   Render requested ─► OutputEntity per chosen variant, stage RENDERING
          │
          ▼  per variant (resumable at the variant: OutputEntity.state)
   FILM: reviewed timeline            REEL/SQUARE/TALL: CutPlanner.planReel (EditConfig.forReel,
                                      user-removed ids excluded, speech snap, Beats.alignReel → bpm)
          │
   CutPlanner.withReframe (saliency offsets) ─► Variants.outputSize / fitFor
   MusicTrackBuilder: MusicGenerator(seed, bpm) | user song (AudioDecoder) ─► Ducking.applyToPcm ─► AacEncoder → music.m4a
   RenderEngine: Composition[ sequence(video+audio: clipped MediaItems + Crop/Presentation/Blur effects),
                              sequence(audio, looping: music.m4a) ] ─► Transformer (H.264 + AAC) ─► render.mp4
   MediaStoreExporter.export → Movies/Meera Edits; verify (duration ≈ expected, video + audio)
          │
   all variants ─► stage DONE (notification)
```

Every stage transition and per-item completion is written to Room *before* the next item
starts (`ProjectRepository.apply(event)` runs `ProjectStateMachine.next`). `PipelineRunner.run`
reads the journal and does only what is left, so the foreground service and `ResumeWorker`
(re-run by WorkManager after process death, or when the service could not be started) are
interchangeable. Cancel and Android 15's `onTimeout` just stop; the journal says where.

## Plugging in an on-device model (`Scorer`)

`domain/analysis/Scorer.kt`:

```kotlin
interface Scorer {
    val id: String
    fun score(candidate: Clip, features: SourceFeatures, frameProvider: (Double) -> GrayFrame?): ScorerOutput?
}
data class ScorerOutput(val aiScore: Double?, val peopleScore: Double?, val tags: List<String>, val model: String)
```

1. Implement `Scorer` (e.g. a CLIP ViT-B/32 ONNX runner). Return `aiScore` (shot quality,
   0..1), `peopleScore` (people in frame, 0..1) and `model = "clip"`. `frameProvider(t)` hands
   back the sampled grey frame nearest `t` should the model want pixels; a real model will
   usually re-decode an RGB frame at 224 px itself via `MediaMetadataRetriever`.
2. Register it in `di/AppModule.scorers()` alongside `TechnicalScorer`.
3. Nothing else changes: `Candidates.score` stores the outputs on each `Clip`;
   `Appeal.applyToPool` ranks `aiScore`/`peopleScore` within the pool (10th-90th percentile,
   as the Windows app does) and `Appeal.compute` gives a `"clip"` model up to `aiWeight` (0.35)
   of the appeal and people 0.12 (0.24 with `peoplePriority`), renormalising the technical
   share. `Explain.describe` already emits "among the best-looking shots" / "people" when the
   ranks are present.

Speech: replace `SpeechDetector.probabilities()` with a Silero VAD runner that returns one
probability per 512-sample chunk; `rangesFromProbabilities` (the ported Silero range rules)
and everything downstream (speech snap, ducking blocks, "has speech") stay as they are.

## Media3 notes (1.11.1)

- `EditedMediaItemSequence.Builder(setOf(TRACK_TYPE_AUDIO, TRACK_TYPE_VIDEO))` on the clip
  sequence makes Transformer generate silence for clips without sound, so mixing never fails.
- The music is a second, audio-only, *looping* sequence; Transformer's AudioGraph normalises
  each input's sample rate and channel count to the first input's format before mixing.
  Ducking, fades and volume are baked into the music PCM before AAC encoding, so no custom
  AudioProcessor is needed.
- Per-clip video effects: `Crop(left, right, bottom, top)` in NDC (saliency-placed), or
  `GaussianBlurWithFrameOverlaid(sigma, scaleSharp, scaleSharp)` + `Presentation` with
  `LAYOUT_SCALE_TO_FIT_WITH_CROP` for blurred bars, then `Presentation.createForWidthAndHeight`
  for the 1080p output size.
- No cross-fade exists in Transformer; clips are hard cuts.
- `Transformer` must live on a Looper thread: `RenderEngine` owns a `HandlerThread`, polls
  `getProgress` every 500 ms and cancels through `transformer.cancel()` on coroutine cancellation.
