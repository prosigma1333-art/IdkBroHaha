# Story Maker

Type a story, pick background videos (shown at 5x, switching every 15 s), get a vertical MP4 with an offline Kokoro voice, captions and optional looping music. Background videos are muted.

## Build
Upload a project zip to the root of the repo. **Actions** unzips it, removes the zip and builds. Download **StoryMaker-apk** from the finished run.
If `.github/workflows/build.yml` itself changes, edit that file by hand.

## Use
With one background video it plays as it is, muted. With two or more they run at 5x and switch every 15 s.

The first preview downloads the voice (about 300 MB). Keep the app open while it exports.

## Moods and effects
Put tags in the story. A tag lasts until the next one.

- Moods: normal, happy, excited, cheerful, sad, angry, shout, calm, soft, whisper, scared, nervous, tense, serious, dramatic, mysterious, bored, hurried
- Tune: `[speed 1.2]` `[pitch 0.9]` `[volume 1.3]` `[gap 0.6]`, or combined: `[sad, speed 0.7]`
- One silence: `[pause 2]`
- Character voices: `[voice emma]`
- Your own mood: `[define ghost speed 0.7 pitch 0.85]`, then `[ghost]`

## Notes
- arm64 phones, Android 10 or newer, English only.
- `debug.keystore` is a throwaway test key. Make a private one before publishing the app.
- Libraries: sherpa-onnx (Apache 2.0), Kokoro (Apache 2.0), AndroidX Media3. The voice data includes espeak-ng (GPL-3.0); check that before distributing the app.
