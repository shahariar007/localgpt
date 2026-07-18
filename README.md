# LocalGPT

Offline ChatGPT-style Android app powered by **Google Gemma 3n** on-device via MediaPipe GenAI / AI Edge LiteRT.

Everything runs on the phone after a one-time model download — chat, images, and speech stay local.

## Features

- **Text chat** — multi-turn conversations with Gemma 3n
- **Vision** — camera or gallery image + optional text prompt
- **Speech-to-text** — mic input fills the chat field
- **Model download** — Hugging Face download with progress and a foreground notification
- **Chat UX** — typing indicator, copy reply, regenerate last answer, clear session
- **Themes** — Material 3 light/dark from system settings

## Architecture

```
Flutter (Dart UI)
  ModelSetupPage → ChatPage
  GemmaService / ModelDownloader  (MethodChannel + EventChannel)
        │
        ▼
MainActivity.kt
  ├── GemmaEngine.kt          → MediaPipe LlmInference (CPU, then GPU)
  └── ModelDownloadService    → foreground download of gemma.task
```

| Layer | Path |
|-------|------|
| UI & flow | `lib/main.dart`, `lib/model_setup_page.dart`, `lib/chat_page.dart` |
| Flutter bridges | `lib/gemma_service.dart`, `lib/model_downloader.dart` |
| Native channels | `android/.../MainActivity.kt` |
| Inference | `android/.../GemmaEngine.kt` |
| Download | `android/.../ModelDownloadService.kt` |

**Platform note:** Gemma inference is implemented for **Android only**. The `ios/` folder is the stock Flutter runner and is not wired to the model.

## Requirements

| Requirement | Value |
|-------------|--------|
| Platform | Android (arm64 device recommended) |
| minSdk | 26 |
| ABI | `arm64-v8a` only |
| Dart SDK | ^3.12.2 |
| Network | First-time model download only |
| RAM | Enough free memory for Gemma 3n (largeHeap enabled) |

Permissions used: internet, notifications, foreground service, microphone, camera, and media/storage (for gallery picks).

## Getting started

```bash
flutter pub get
flutter run
```

On first launch:

1. Open the setup screen and tap **Download model**.
2. The app fetches [`gemma.task`](https://huggingface.co/shahariar007/gemma_model/resolve/main/gemma.task) from Hugging Face and saves it under app support as `models/gemma.task`.
3. When the file is ready, load the model and start chatting.

You can leave the app during download; progress continues via a foreground notification.

Model files (`*.task`) are not committed to the repo.

## Build release

```bash
flutter build apk --release
# or
flutter build appbundle --release
```

### Signing (optional)

Create `android/key.properties` (gitignored):

```properties
storePassword=...
keyPassword=...
keyAlias=...
storeFile=../path/to/upload-keystore.jks
```

If `key.properties` is missing, release builds use the debug keystore. Never commit keystores or passwords.

## Engine defaults

Configured in `GemmaEngine.kt`:

- maxTokens: 2048  
- topK: 40 · topP: 0.95 · temperature: 0.8  
- Vision modality enabled (up to 5 images)  
- Tries CPU first, then GPU (GPU can help with vision)

## Project layout

```
lib/                  Flutter UI and platform channel clients
android/app/src/main/kotlin/dev/mortuza/localgpt/
                      Native MediaPipe engine + download service
assets/models/        Optional manual model placement notes
```

## License / model

App code is this repository. The Gemma model is downloaded separately from Hugging Face and is subject to Google’s Gemma terms and the model card on that host.
