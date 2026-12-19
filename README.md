# Local LLM on a WearOS Device


Run local GGUF language models on your Android phone and chat with them directly from your Wear OS watch—completely offline.

<img width="280" height="280" alt="1794daef-6ede-4f13-a595-c8353c89bd29" src="https://github.com/user-attachments/assets/68ef0b59-cd6e-4426-9bd3-c293e1faa7de" />

## How it works

The watch and phone communicate directly over Bluetooth/Wi-Fi using the **Wear OS Data Layer API** (`MessageClient`). No internet connection or local network server is needed.

1. The watch sends the user's prompt to the phone via `/ai/request`.
2. A background `WearableListenerService` on the phone wakes up, loads the prompt into `llama.cpp`, and starts generating tokens locally.
3. As each token is generated, the phone streams it back to the watch over `/ai/stream` so the reply appears word-by-word, followed by `/ai/stream_end` when finished.

## What it does

- **Wear app (`:wear`)**
  - Captures text input via keyboard
  - Sends text requests over the Wear OS Data Layer on `/ai/request`
  - Listens for `/ai/stream` and `/ai/stream_end`
  - Displays conversation thread with per-message starring

- **Phone app (`:mobile`)**
  - Listens for Wear OS requests in a `WearableListenerService`
  - Runs local user-uploaded GGUF models via llama.cpp C++ JNI (`libllama_jni.so`) with ARM64 Neon optimizations
  - Keeps a rolling local chat history window
  - Streams response tokens back to the watch

## Local communication paths

- Request: `/ai/request`
- Response: `/ai/response`
- Stream: `/ai/stream`
- Stream End: `/ai/stream_end`

## Notes

- The system is designed to work completely on-device without cloud services or internet permissions.
- Models are loaded in memory and executed on CPU ARM Neon threads.
