# Passport Photo Easy

An Android app for taking a passport photo at home. It guides you while you take the photo, crops it to the
official size, and saves it to your phone, ready to print or add to an online form.

<p>
  <img src="docs/screenshots/choose.png" width="200" alt="Choose screen: pick the document the photo is for">
  <img src="docs/screenshots/take-photo.png" width="200" alt="Take photo screen: diagram of the required size and head position">
  <img src="docs/screenshots/review.png" width="200" alt="Review screen: the cropped photo and the results of the automatic checks">
  <img src="docs/screenshots/save.png" width="200" alt="Save screen: digital files and a 4 × 6 print sheet">
</p>

## Features

- **Pick your document.** US passport (2 × 2 in), Indian passport (35 × 45 mm), or a standard size. Each one has its own
  rules for size, head position and expression.
- **Guided camera.** An oval guide and spoken tips like "move back". It can take the photo for you once you're in
  position.
- **Automatic crop.** Finds your face and crops the photo to the rules. You can drag and pinch to adjust.
- **Optional edits.** A white background and a light "Enhance photo". The app always tells you when a photo was edited.
- **Ready to submit.** Saves the photo you reviewed as a digital file for online forms, and as a 4 × 6 print sheet to
  cut out.
- **Private.** Everything runs on the phone. The app has no internet permission.

## Tech stack

- Kotlin and Jetpack Compose
- CameraX for the camera
- ML Kit for face detection and for separating the person from the background
- MVVM: ViewModel, StateFlow and coroutines, with Hilt for dependency injection
- Robolectric and on-device tests

## How it's built

```
Screens  ──events──▶  PhotoViewModel  ──▶  PhotoProcessor      image work: crop and edits
   ▲                        │         ──▶  ImageRepository     open and save photos
   └────── UI state ────────┘         ──▶  SettingsRepository  saved settings
```
