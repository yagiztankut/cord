# WearMind

Local-first Wear OS + Android phone AI assistant.

## What it does

- **Wear app (`:wear`)**
  - Captures text input via keyboard
  - Sends text requests over the Wear OS Data Layer on `/ai/request`
  - Listens for `/ai/stream` and `/ai/stream_end`
  - Displays conversation thread with per-message starring

- **Phone app (`:mobile`)**
  - Listens for Wear OS requests in a `WearableListenerService`
  - Runs local GGUF models via llama.cpp C++ JNI (`libllama_jni.so`) with ARM64 Neon optimizations
  - Keeps a rolling local chat history window
  - Streams response tokens back to the watch

## Build

```powershell
.\gradlew.bat :wear:assembleDebug :mobile:assembleDebug
```

## Local communication paths

- Request: `/ai/request`
- Response: `/ai/response`
- Stream: `/ai/stream`
- Stream End: `/ai/stream_end`

## Notes

- The system is designed to work completely on-device without cloud services or internet permissions.
- Models are loaded in memory and executed on CPU ARM Neon threads.
