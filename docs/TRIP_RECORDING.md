# Trip recording and telemetry HUD

Draft specification and design · 2026-12-14 · TVSRideCompanion fork

## Product contract

**Trip Record** captures one original camera clip and a separate time-stamped stream of Bluetooth telemetry. After the ride, the rider can place a configurable HUD over the clip, preview it, and export a new MP4. The original clip and telemetry remain available for another edit or export. A layout choice never changes which vehicle data is recorded.

The first implementation targets the Mexican Ronin 225 U368. The editor and exporter work from a vehicle-specific signal catalog so other drivers can supply fields without creating another recording screen. Offline replay of the parked capture can exercise the feature while live U368 Bluetooth discovery is being validated.

### User flow

1. **Capture** opens from Home. The screen shows the rear camera preview, vehicle connection state, microphone control, and **Record**. The phone can record video while the vehicle is disconnected. The telemetry badge shows **Waiting for vehicle** until valid frames arrive.
2. **Record** starts a trip project and the camera. While recording, show elapsed time, a clear recording indicator, telemetry status, and **Stop**. Rotate the phone before starting to choose portrait or landscape, then lock the capture screen orientation until the clip finalizes.
3. **Review** opens once a playable clip is saved. The rider can also reopen it from **Recordings** in Trip Record. Review has playback and scrubbing, a **HUD** editor, a **Sync** adjustment, **Export original**, and **Export with HUD**. Recordings shows each project's size and has a confirmed delete action for its private video, telemetry and layout.
4. **Add element** lists the vehicle's fields independently of the app's live dashboard. The picker shows whether the clip contains samples for each field. The rider can keep several instances of the same field, such as a large speed number and a smaller speed gauge.
5. **Select an element** to drag it, resize it with handles, set opacity and rotation, bring it forward or back, duplicate it, or remove it. The property panel also provides keyboard-accessible numeric inputs for exact placement, size, rotation, and opacity. A field that supports different presentations can use a value, gauge, or indicator format.
6. **Export with HUD** renders a new clip from the saved camera video, current layout, and telemetry timeline. Show progress and cancellation. The same trip can produce several exports with different layouts or sync adjustments.

```text
TRIP RECORD                          REVIEW TRIP
Vehicle: Connected                   ┌───────────────────────────┐
┌───────────────────────────┐        │ Video          [Gear  3] │
│ Live camera preview       │        │   [Speed       42 km/h]   │
└───────────────────────────┘        └───────────────────────────┘
Audio  Off                           Play  ━━━━━●━━━━━━  00:24 / 03:10
                 [Record]            [Add element] [Sync] [Export]

RECORDING                            SELECTED ELEMENT
● 00:24 · Receiving telemetry         Speed · Numeric value
                  [Stop]             Position · Size · Opacity · Rotation
```

### Initial scope and defaults

- One active clip per trip project. Start and Stop are explicit (from the Capture screen or the ongoing recording notification). Leaving the recording screen or switching to navigation keeps the clip recording in the background through `TripRecordingService`, and an in-app **Screen off** mode blanks the OLED display and pauses preview rendering to save battery while recording. Review and editing happen after finalization.
- Rear camera with selectable quality (`480p`, `720p`, `1080p` default, `4K`) and target frame rate (`24 fps`, `30 fps` default, `60 fps`), filtered against hardware capabilities with automatic fallback. The saved clip determines the export aspect ratio and default dimensions. Microphone is off by default and requires its own permission if enabled. Export preserves recorded audio when present.
- Start with a blank layout or a preset containing speed, RPM, and gear. Store the HUD layout per trip. The rider can save it as a preset and reuse it as an editable copy. Export jobs snapshot their settings when started.
- Pause and resume within a clip, multi-camera or multi-clip editing, external video import, and capture with the screen locked are separate follow-up work. First release uses post-recording HUD preview. This keeps video capture and export independent.

### HUD field coverage

Every documented **vehicle telemetry field** in the selected Bluetooth frame definition gets a catalog entry, including status bits and fields with uncertain interpretation. Structural bytes such as the checksum and terminator belong in packet diagnostics. The app captures recognized telemetry-frame payloads even when they contain fields the rider hasn't added to the HUD. Catalog entries can be added later and used with an older trip if its stored frames contain the required bytes.

Use the local Ronin protocol inventory to verify the U368 catalog. The current driver accepts five captured frame types. Add validation and catalog entries for documented packets such as `5A 16` as part of this work. The picker uses the full catalog. [Local Ronin protocol inventory](../../research/protocol.md#cluster--phone)

| Frame | Example elements and behavior |
| --- | --- |
| `5A 10` | Speed, RPM, odometer, throttle, top and average speed, fuel raw value, and switch state |
| `5A 11` | Gear, shift indication, ride mode, service reminder, diagnostic and indicator states, and firmware field |
| `5A 12` | Cruising-range and trip fields. Fields such as lean angle and torque are available with an experimental or raw label until their meaning and units are confirmed. |
| `5A 16` | Defined lap and timing fields. The parked capture has no samples for this frame, so those fields are unavailable in that clip. |
| `5A 18` | Battery voltage, engine and intake temperatures, and the documented pressure, injection and runtime fields. Ambiguous fields keep source-specific names and raw values. |
| `5A 19` | Trip A/B distance, trip mileage and average speed, and distance to empty |

Display fuel as **Fuel (raw)** while the meaning of the byte is unconfirmed. Use the `5A 18` engine-temperature field for the default temperature widget. The other temperature field can be selected separately with its frame label. Enumerated fields preserve unknown codes without translating them into a known state. A real zero is displayed as zero. Missing values display **—** or are hidden according to the widget setting. Recording these fields never triggers cluster actions.

## Technical design

### Capture and playback paths

```mermaid
flowchart LR
    A[CameraX recorder] --> V[Original MP4]
    A --> S[Recording clock anchors]
    B[Existing BLE receive path] --> T[Time-stamped telemetry]
    V --> P[Review player]
    S --> L[Trip timeline]
    T --> L
    H[HUD layout] --> R[Shared HUD renderer]
    L --> R
    R --> P
    R --> E[Media3 export]
    V --> E
    E --> M[New MP4 with HUD]
```

| Component | Design |
| --- | --- |
| Capture UI and controller | Compose screen with CameraX Preview and VideoCapture/Recorder. Use recording callbacks for starting, stopping, and saving the clip. Keep a single capture session across recomposition and prevent concurrent start/stop. [CameraX recording architecture](https://developer.android.com/media/camera/camerax/video-capture) |
| BLE telemetry tap | Stamp inbound notifications with a monotonic time at receipt, before decoding or dispatch. Carry it into the existing frame event alongside its wall-clock timestamp. Use the active driver's validation and retain a copy of the **decoded frame bytes** for accepted telemetry frames. Enqueue asynchronously into a single trip writer. Give the recording stream bounded buffering and log any overflow as a data gap. |
| Telemetry decoding | Extend the driver with, or pair it with, a versioned table of telemetry field definitions. Decode the saved frames with that table to build per-signal time series. Share byte interpretation and scaling with the live decoder where they overlap. Build the HUD from those series so fields absent from the live reducer are still selectable. |
| Playback and editor | Use Media3 ExoPlayer for the source clip. Place a gesture and selection layer above the exact displayed video bounds. Drive the HUD preview from player media time, including while paused or scrubbing. |
| Renderer and export | Use a shared Android Canvas HUD renderer for preview and the dynamic Media3 bitmap overlay. Export evaluates the same layout and timeline using each output frame's presentation time. Let Transformer encode a separate MP4. Match aspect ratio and audio behavior to the source. Measure export performance before choosing bitmap cache and upload strategy. [Media3 Transformer](https://developer.android.com/media/media3/transformer), [time-dependent bitmap overlay](https://developer.android.com/reference/androidx/media3/effect/BitmapOverlay) |

The current `RideLog` stores connected-period summaries. Trip recording owns its video, sensor timeline and layout, with an optional reference to the matching ride summary. The recording taps individual inbound frames so fields retain their arrival times and original payloads. The live `Session` snapshot continues to serve the existing dashboard.

### Synchronization

The video needs a mapping from **media presentation time** to the **phone's monotonic clock**. The Record tap timestamps camera startup for diagnostics. The sync adapter establishes the first video frame's time separately.

1. Start the telemetry journal immediately before asking CameraX to record, retain the timestamp of the request, and stamp each received BLE frame with `SystemClock.elapsedRealtimeNanos()`. Store the local wall-clock start separately for the recording list. [Android monotonic clock](https://developer.android.com/reference/android/os/SystemClock)
2. Stamp CameraX `Start`, `Status`, and `Finalize` callbacks on receipt. Save the recorded-duration statistics from early and later callbacks. On finalization, inspect the actual video timeline and establish the adapter's mapping from Media3 presentation timestamps to clip-relative microseconds. Use presentation timestamps to handle variable frame rate. [CameraX Start event](https://developer.android.com/reference/androidx/camera/video/VideoRecordEvent.Start), [CameraX RecordingStats](https://developer.android.com/reference/androidx/camera/video/RecordingStats)
3. For the prototype, estimate video time zero with `callbackMonotonicNs − recordedDurationNs` from a short run of early valid status observations. Compare the estimate with the start callback and later observations, then measure the offset and drift on the Pixel using a filmed test marker and a telemetry event tied to the same clock. Callback timing is approximate. If the probe shows the estimate misses the agreed tolerance, investigate a camera/encoder timestamp anchor before claiming automatic alignment. Camera sensor timestamps can be compared directly with the system monotonic clock only when the device declares the matching timebase. [Camera2 sensor timestamp](https://developer.android.com/reference/android/hardware/camera2/CaptureResult#SENSOR_TIMESTAMP)
4. Store the measured or estimated anchor and an editable `hudDelayMs`. For video position `tUs`, look up telemetry at `videoZeroMonoNs + tUs × 1000 − hudDelayMs × 1,000,000`. Positive delay moves the HUD later. The **Sync** control offers signed millisecond adjustment and a reset to the automatic estimate.
5. For each field, use the latest sample at or before the requested time. A field is missing until its first sample or after its configured freshness limit. Start with three seconds for the roughly one-second U368 frame families and tune by cadence. Mark disconnect boundaries explicitly and resume each widget only after a fresh sample for that field. This avoids a stale speed or gear being carried across a Bluetooth outage.

The first release uses sample-and-hold so the video does not invent intermediate measurements. Alignment measures when the phone received each frame. A Bluetooth frame provides no verified ECU sampling timestamp in the current U368 profile.

### Files and layout model

A trip project uses an app-private directory with a generated ID. The original and telemetry are immutable after finalization. Layout and sync settings remain editable.

| Record | Contents |
| --- | --- |
| `trip.json` | Schema version, trip ID, vehicle profile and decoder revision, wall-clock creation time, capture state, video geometry and duration, time anchors, and optional ride-summary ID |
| `original.mp4` | Camera video and optional audio |
| `telemetry.jsonl` | Header with model and frame format, then ordered frame records with monotonic offsets in microseconds, frame ID and bytes, plus segment boundaries and dropped-frame markers |
| `hud.json` | Layout revision, preset reference, widget list, and the sync offset |
| Export job | Snapshot of trip ID, layout revision and sync offset, progress, output location, and success or error result |

- Use a stable signal ID with a source frame and field identity. For fields that exist in two frames, maintain separate source IDs and document any preferred source. Store type, unit, conversion, available presentations, and freshness in the catalog. Preserve decoder revision in each trip so a parser change doesn't silently change an existing export.
- Each element stores a widget ID, signal ID, visual type, center `(x, y)`, width and height, rotation in degrees about its center, opacity from 0 to 1, and layer order. Coordinates are normalized to the **oriented video rectangle** with origin at the top left. The editor excludes the letterbox area from placement. Keep widget rotation separate from camera orientation. Defaults and preset placement are aspect-aware.
- Write telemetry in batches off the BLE callback and periodically flush. Persist capture states atomically: preparing, recording, finalizing, ready, interrupted, or failed. After an interruption, offer review only if the MP4 has a playable video track. Preserve a recovered clip and any usable telemetry prefix together, with its interruption marked.
- Reserve working space for the original, telemetry and export. On low storage or encoder failure, keep the playable source, report which operation failed, and allow retry. Export into a temporary file and publish only when complete. Use MediaStore for completed exports on Android 10+ and the document picker on Android 8–9. Keep the original and project data private unless the rider explicitly exports a copy. [Android shared media storage](https://developer.android.com/training/data-storage/shared/media)

### Integration in the fork

- Add a Trip Record destination from Home and dedicated Compose screens for Capture, Recordings, and Review. Keep camera and media logic out of Composables. Use the existing theme and controls. The foreground capture UI keeps the screen on for the clip and restores normal behavior at finalization.
- Reuse the existing GATT receiver and model selection. Camera enablement adds the runtime `CAMERA` permission on entry to capture, plus `FOREGROUND_SERVICE_CAMERA` and `FOREGROUND_SERVICE_MICROPHONE` for background trip capture. Request `RECORD_AUDIO` only when the rider enables the microphone (and include the microphone foreground-service type only when audio is enabled and granted). Update the fork's exact merged-permissions CI assertion alongside those changes. The trip feature adds no cluster writes.
- Keep the first build on the fork's Android API 26 minimum and compile SDK 34 if compatible CameraX and Media3 releases satisfy the prototype. Check the selected artifacts' compile-SDK requirements before pinning versions. Make an SDK upgrade an explicit build change if required.
- Run one export at a time while Review is active. Cancellation, editor changes, app interruption or export failure leave the original intact. Interruption of an export can be retried from its saved settings. Nothing requires a TVS account or a network connection.

## Delivery and acceptance

1. **Capture and sync spike.** Record on the Pixel, run the same trigger at the beginning and end of a ten-minute bench clip, and compare telemetry receipt markers to visible video markers. Initial target **within 250 ms** at each marker after alignment. Publish measured startup offset and drift before choosing the final anchor strategy. Check portrait and landscape, device rotation, and silent and audio capture.
2. **Trip storage and replay.** Replay an inbound-only U368 fixture against a synthetic video timeline. Verify checksum rejection, field timing, stable ordering for equal timestamps, BLE gaps and reconnect, wall-clock jumps, stale expiration, and recovery of truncated telemetry journals. Assert coverage of all fields in the selected catalog, including experimental and unsampled fields.
3. **HUD editor.** Demonstrate moving, resizing, rotating, changing opacity, and layering two overlapping elements independently. Save, reopen, rotate the review UI, and scrub the same clip. Verify the normalized layout and sync settings survive all of those operations.
4. **Export.** Export the same trip twice with different layouts and confirm the original file hash is unchanged. Confirm the exported clips show speed, gear and voltage updates at the correct media times, preserve the video aspect ratio and recorded audio, and agree with the preview on placement and opacity. Exercise video-only sessions, permission denial, low storage, interrupted capture, and export cancellation.
5. **Bike validation.** Once the fork connects to the U368 on the bike, repeat capture and export with the existing read-only driver. Verify live timestamps and the selected fields against the cluster as conditions change. The current parked packet capture is the decoder fixture, with live camera-plus-bike validation still pending.
