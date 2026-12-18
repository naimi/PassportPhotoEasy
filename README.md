# Passport Photo Easy

An Android app that helps you take a passport or visa photo at home that meets the official rules, then saves it
ready to upload or print.

<p>
  <img src="docs/screenshots/choose.png" width="250" alt="Choose screen: pick the document the photo is for">
  <img src="docs/screenshots/take-photo.png" width="250" alt="Take photo screen: diagram of the required size and head position">
  <img src="docs/screenshots/guidelines.png" width="250" alt="Photo guidelines: illustrated do's and don'ts">
</p>

## What it does

- **Pick the document.** US passport, visa and green card; Indian passport and OCI; or a standard size
  (2 × 2 in, 35 × 45 mm, 50 × 70 mm). Each has its own size, head-size and eye-height rules.
- **Guided camera.** A live oval guide, spoken hints ("move back", "hold your head straight") and an optional
  auto-capture with a countdown once you're framed well.
- **Automatic framing.** Finds the face and crops the photo to the rules; drag and pinch to fine-tune.
- **Checks before you save.** Head size, eye height, head tilt and turn, eyes open, expression, side lighting,
  background and shadows, each with a short tip to fix it.
- **Optional edits, clearly marked.** A white background, and "Enhance photo": evens out side lighting, corrects
  exposure and color, reduces camera grain, sharpens slightly and levels a small head tilt. It never smooths skin or
  changes features, and the app always says when a photo was edited.
- **Ready to submit.** Saves digital files that meet each portal's limits (for example 600 × 600 px under 240 KB for
  the DS-160) and a 4 × 6 print sheet with cut marks.
- **Private.** Photos are processed on the phone. The app has no internet permission.

## Tech stack

- **Kotlin** and **Jetpack Compose** (Material 3, light and dark themes)
- **CameraX** for the preview, live analysis and capture
- **ML Kit** face detection (landmarks, head angles, eyes open, smile) and subject segmentation for the white background
- Custom image processing for the enhancement: brightness map with mirror-based side-light correction, grain
  reduction that adapts to the measured noise, unsharp mask
- **MVVM** with one-way data flow: ViewModel, StateFlow and coroutines, with **Hilt** for dependency injection
- **Robolectric** unit tests that render the drawings and screens and check the image processing, plus on-device
  instrumented tests

## Architecture

State flows down and events flow up:

```
Screens  ──events──▶  PhotoViewModel  ──▶  PhotoProcessor      face detection, crop, edits, checks, print sheet
   ▲                        │         ──▶  ImageRepository     open photos, save to the gallery
   └──── PhotoUiState ──────┘         ──▶  SettingsRepository  chosen document, camera settings
```

- **`PhotoUiState`** is one immutable object with everything the screens show. Only the ViewModel makes new versions.
- **`PhotoViewModel`** exposes it as a `StateFlow` and takes events such as `onPhotoPicked` and `onWhitenChanged`. It
  also runs the pipeline: automatic framing for each new photo, then a crop and checks 300 ms after the last change. A
  new change cancels work in progress.
- **`App()`** is the only composable that sees the ViewModel. It passes state and lambdas to the screens, and handles
  one-off `UiEvent`s: messages, Open and Share. Permission, photo picker and CameraX code stays in the UI.
- **`PhotoProcessor`, `ImageRepository` and `SettingsRepository`** are interfaces bound in `AppModule`. The ViewModel
  holds no `Context`, and unit tests swap in fakes and virtual time.

Code is grouped by layer, under `app/src/main/java/com/example/passportphoto`:

| Folder | What's in it |
| --- | --- |
| `ui` | Screens, theme, drawings, `PhotoViewModel` and `PhotoUiState` |
| `processing` | Framing, head measurement, checks, background, enhancement and print sheets |
| `data` | Repositories and image files |
| `model` | Document rules and guidelines (`PhotoSpec`), and `HeadMeasure` |
| `di` | Hilt bindings |

## Build and run

Open the project in Android Studio and run the `app` configuration, or from a terminal:

```sh
./gradlew assembleDebug        # build the APK
./gradlew testDebugUnitTest    # run the unit tests
```

Requires Android 10 (API 29) or later.

The screenshots above are rendered by `ScreenshotTest`; to refresh them, run the unit tests and copy the files from
`app/build/screenshots` to `docs/screenshots`.

The person in the example photo is AI-generated, not a real person.
