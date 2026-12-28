# SendSpinDroid Project Memory

## Overview

SendSpinDroid is a native Kotlin Android client for SendSpin. It acts as a **Player**-role client: it connects to a SendSpin server over WebSocket, synchronizes its local clock to the server, and renders timestamped PCM audio with continuous sync correction.

## Application Architecture

SendSpinDroid is a **synchronized audio player** that connects to SendSpin servers:

```
SendSpin Server ──WebSocket──► SendSpin ──► SendSpinEngine ──► SyncAudioPlayer (AudioTrack) ──► Audio Output
                    │
                    ├── JSON messages (metadata, state)
                    └── Binary messages (timestamped audio PCM)
```

## Key Components

### Modules
- `:shared` - Kotlin Multiplatform: protocol, Noise, pairing, transports, clock filter
- `:player` - Android library: `SendSpin`, `SendSpinEngine` (the decode pipeline and its player), `SyncAudioPlayer`, decoders, `InboundConnections`, `NsdAdvertiser`. No UI and no app settings; it reaches the app only through `SendSpinHost` and the engine's constructor. Its R8 rules are in `player/consumer-rules.pro`
- `:app` - UI, `PlaybackService`, `UserSettings` and `AppSendSpinHost`

### SendSpin (`player/.../sendspin/SendSpin.kt`)
- WebSocket connection via Ktor, dialled or accepted (`InboundConnections`), Noise-encrypted
- Protocol parsing (JSON + binary), in `SendSpinProtocolHandler`
- Clock synchronization (`TimeSyncManager`, `SendspinTimeFilter`)
- Hands stream events and audio chunks to `SendSpinEngine`, which decodes them for `SyncAudioPlayer`

### PlaybackService (`playback/PlaybackService.kt`)
- Android MediaLibraryService for background playback
- MediaSession for lock screen/notification controls
- Android Auto browse tree support

## SendSpin Protocol

### Text Messages (JSON)
- `server/state` - Server state and track metadata
- `group/update` - Group playback state changes
- `stream/start` - Audio stream beginning
- `stream/end` - Audio stream ending

### Binary Messages
Every application message is a WebSocket binary message carrying one Noise
transport message. After decryption, byte 0 is the message ID:

```
  0:     JSON message body (UTF-8)
  1:     Fragment: [1][flags][orig_type][data] first, [1][flags][data] after
         (flags bit 1 = first, bit 0 = last)
  2-3:   Reserved
  4:     Audio chunk
  8-11:  Artwork channels 0-3 (announce/part/cancel; channel 0 album art and
         channel 1 the artist image are declared)
  16-23: Visualizer (not claimed)

Audio chunk (13-byte header):
Byte 0:      Message ID 4
Bytes 1-8:   Timestamp (big-endian int64, server clock microseconds)
Bytes 9-12:  send_ahead (big-endian uint32, microseconds)
Bytes 13+:   Encoded audio frame
```

### Audio Format
- 48kHz default sample rate; PCM and FLAC also offer the candidate rates in `SendSpinProtocol.AudioFormat.SUPPORTED_SAMPLE_RATES` (up to 384kHz, aiosendspin's limit), filtered at connect by `AudioDecoderFactory` probing the device output and FLAC decoder (Opus stays at 48kHz). Through the mixer (no bit-perfect DAC) only rates up to the mixer's own (`AudioDecoderFactory.mixerSampleRate`, at least 48kHz) are offered: Android resamples everything else down, so higher rates cost bandwidth and gain nothing. Buffers are capped in bytes (`SendSpinProtocol.Buffer`)
- 16-bit, 24-bit, or 32-bit signed PCM (negotiated via client hello)
- Quality ladder (`QualityLadder`, shared): Opus, FLAC 16, FLAC 24, PCM 16, 24, 32, all at 48kHz.
  Settings has one Low/Normal/High choice for Wi-Fi and one for mobile data (Opus/FLAC/PCM); each
  resolves to the highest step of its codec the device plays (`AudioDecoderFactory.supportedQualitySteps`).
  The hello lists every supported step, the chosen one first. A setting change into another codec reconnects
  for a new hello: Music Assistant picks each session's rate and depth (following the track's native rate)
  from the hello's first codec, and that outranks `format`. Within a codec, `format` moves the stream without
  a gap. FLAC 24 decodes via float output (`PcmConverter`)
- FLAC decoder input buffers are sized from the STREAMINFO (`FlacFrames.maxFrameBytes`): the platform
  decoder's own 32 KB is too small for 24-bit stereo from 88.2kHz up. `MediaCodecDecoder` queues back every
  input buffer it takes (a kept one is lost to the codec, and with all four lost it decodes nothing more),
  and makes the codec again with more room for a frame that still does not fit
- Stereo (2 channels): only stereo is advertised, as a change of channel count
  needs a new AudioTrack and so cannot be gapless
- Audio sample data is little-endian; header timestamps are big-endian

### Clock Sync (`TimeSyncManager`)
rc2 rules: bursts of at least 8 `client/time`, each sent only once the previous
reply is in (matched by the echoed id); a reply missing for 1.5s ends the burst as
invalid. Only a valid burst feeds the filter, once, with its lowest positive
max_error. Bursts start at most 3s apart once converged.

### Stream Clear
`stream/clear` without `from_timestamp` flushes everything. With it
(`SendSpinEngine.onStreamClearFrom`), only chunks timestamped at or after it go:
the decode generation moves on but keeps that cutoff for its chunks
(`partialCuts`), the decoder hands back and flushes what it holds, and
`SyncAudioPlayer.clearFrom` drops the queued chunks past it. Audio already in the
track still plays, and the overlap trim drops new audio up to where it ends.

### Client State (`client/state`)
Reports client state to server:
- `available`: boolean, false only while another app holds the output (rc2: it
  no longer means "clock synchronized"). With the player role active, the first
  `client/state` of a connection waits until the time filter has a measurement
- `player` (while the player role is active): `volume` 0-100, `muted`,
  `output_delay_ms`, `required_lead_time_ms`, `min_buffer_ms`,
  `supported_commands`, and `format` when a quality change overrides the
  hello's order
- `artwork` (while the artwork role is active): the channel configuration

## Audio Pipeline

The shipped audio pipeline uses Android's `AudioTrack` (Java API) in `MODE_STREAM` (push mode). Incoming binary WebSocket frames are decoded to PCM (if encoded), anchored against the synchronized server clock via a Kalman time filter, and written to `AudioTrack` with sample insert/drop correction to maintain sync.

Key modules:
- **Protocol** - WebSocket connection, JSON/binary frame parsing (`sendspin/protocol/`)
- **Clock Sync** - 2D Kalman time filter (`SendspinTimeFilter.kt`)
- **Audio Buffer** - Timestamped chunk queue and state machine (`SyncAudioPlayer.kt`)
- **Audio Output** - `AudioTrack` in `SyncAudioPlayer.kt` with DAC-aware start gating and sample insert/drop sync correction

Bit-perfect USB output (opt-in setting, Android 14+): `UsbBitPerfect` sets the preferred mixer attributes
(`MIXER_BEHAVIOR_BIT_PERFECT`) of media on the USB DAC for each player's format, through the engine's
`OutputPreparer`, and the AudioTrack must then use that same `AudioFormat`. Narrower audio goes out in the DAC's
wider slots (24-bit in 32), bits at the top. Android applies no volume there, so `SyncAudioPlayer` leaves the
track at unity and applies the gain and mutes to the samples (untouched at full volume). While a DAC offers it,
the hello offers rates other than 48kHz only where it plays them bit-perfect; a change of DAC reconnects.

AAudio/Oboe would provide callback-precise hardware latency and lower-latency writes, and is a **possible future migration** — but is not the currently shipped path. Code and docs should describe `AudioTrack` as the present audio output.

## Visualizer and Waveform

Both are drawn from the audio this device plays, not from `visualizer@v1`. `SendSpinEngine.onAudioQueued`
hands the decoded PCM to `PlayedAudio`, which keeps it by server time so that what is drawn is what is heard.

- **MilkDrop** (`MilkdropBackground`): butterchurn in a WebView behind Now Playing, from `assets/milkdrop`
  (`butterchurn` 2.6.7 and `butterchurn-presets` 2.4.7 from npm, MIT). `presets.txt` lists the preset names for
  Settings and must match `presets.min.js`.
- **Waveform progress bar** (`WaveformRecorder`): recorded as the track is heard, one 400-byte file a track in
  `noBackupFilesDir/waveforms`. The protocol has no waveform of the whole track.

## Development Environment

- **Platform**: Windows
- **IDE**: Android Studio
- **JAVA_HOME**: `C:\Program Files\Android\Android Studio\jbr`
- **ADB**: `$LOCALAPPDATA/Android/Sdk/platform-tools/adb.exe` (not in PATH)

## Build Notes

Standard Android Gradle build:
```bash
cd android
./gradlew assembleDebug
```

## Debugging Utilities

### ZTE Logging Toggle (`android/zte-logging.bat`)
Nubia/ZTE devices have verbose system logging disabled by default. Use this script to toggle it:

```batch
zte-logging.bat on      # Enable logging (for debugging)
zte-logging.bat off     # Disable logging (saves battery)
zte-logging.bat status  # Show log buffer sizes
```

**Note**: Always disable logging when done debugging - it impacts battery and performance.

## Code Style

- **No emojis**: Do not use emojis in code, logs, or UI strings unless explicitly approved by the user.
- Use ASCII alternatives: `us` instead of `μs`, `->` instead of `→`, `+/-` instead of `±`
- **No self-citation**: Never cite yourself (e.g., "Co-Authored-By: Claude") in commits, comments, or release notes.

## Release Process

**IMPORTANT**: Before creating a new version tag (e.g., `v2.1.3`):
1. Update `versionCode` and `versionName` in `app/build.gradle.kts`
2. Build and test
3. Commit the version bump
4. Then create and push the tag

### versionCode Scheme

Encoded semantic version: `MAJOR * 10000 + MINOR * 100 + PATCH`

| Segment | Digits | Range |
|---------|--------|-------|
| MAJOR   | 4      | 0-9999 |
| MINOR   | 2      | 0-99   |
| PATCH   | 2      | 0-99   |

Examples: `2.0.0` = 20000, `2.1.3` = 20103, `10.5.22` = 100522

**Pre-releases DO increment the versionCode.** Every build a user can install must carry
a strictly higher versionCode than the one it replaces, or Android refuses the update, so
a beta cannot share a code with anything else. Current practice is `base + N` for `BetaN`:

| versionName | versionCode |
|---|---|
| `2.0.0-Beta4` | 20004 |
| `2.0.0-Beta15` | 20015 |
| `2.0.0-Beta24` | 20024 |
| `2.0.0` | 20025 |

Beta1 through Beta3 used `base + (N-1)` (20000, 20001, 20002). `20003` was skipped once,
which realigned the series; from Beta4 onward it has been `base + N`, and that is the only
rule to apply going forward.

**Trap: 2.0.x is offset by 25.** The betas spent 20000-20024, so the stable `2.0.0`
shipped as 20025, and a `2.0.N` patch is `20025 + N` (`2.0.1` = 20026), not the formula's
`20000 + N`, which is a downgrade Android will not install. The formula holds again from
`2.1.0` (20100).

## License

MIT License (see `LICENSE` in repo root).

## Reference Implementation

Python CLI player location: `C:\Users\chris\Downloads\sendspin-cli-main\sendspin-cli-main`

This is a fully working reference implementation. All features work as expected - use it to verify correct behavior when debugging.

Key files to study:
- `audio.py` - Main audio playback with time sync (~1500 lines)
- `protocol.py` - WebSocket protocol handling
- `clocksync.py` - Clock synchronization algorithm

The CLI shows the canonical approach:
- Uses `sounddevice` which provides `outputBufferDacTime` in callback
- State machine: WAITING_FOR_START -> PLAYING -> REANCHORING
- Sync correction via sample insert/drop (+/-4% rate adjustment)
- Measures sync error: `expected_play_time - actual_dac_time`

### Android Deviations from the Python Reference

- **Sync correction**: follows the suggested strategy of the Sendspin `player@v1` spec ("Playback Synchronization") instead of the reference's proportional +/-4% rate. Outside a +/-100us dead band, `SyncAudioPlayer` drops or repeats one 21us step (1 frame at 48kHz) at most every 20ms (`CORRECTION_STEP_US`, `CORRECTION_INTERVAL_US`): about 0.1% speed change against the spec's +/-0.5% over 150ms, enough to absorb 1ms of error per second. When the smoothed error is past what that soft correction brings back inside +/-1ms in 10s (11.5ms, `SNAP_THRESHOLD_US`; rc2 says soft-correct when it can), it resyncs in one shot instead: drop the late leading frames, or insert silence if early. A start, an output that has run dry (an empty queue alone is not an underrun), and an error past 500ms on two consecutive readings (`REANCHOR_THRESHOLD_US`) all go through start gating, which drops the audio that is late and waits for audio that is early. The queue is never discarded for a sync error: the server does not resend.
- **Audio output API**: `AudioTrack` in `MODE_STREAM` instead of `sounddevice`. DAC position is read via `AudioTrack.getTimestamp()` for sync-error measurement and start-gating. `AudioTimestamp.nanoTime` is already on the `System.nanoTime` clock and is used directly. Its readings jitter by about +/-0.65ms on a tablet, so the error is Kalman-smoothed (`SyncErrorFilter`) before it drives corrections. The track is kept fed with silence while idle or waiting to start: a track left to underrun freezes its timestamps.
