# Wearableai

Local-first Wear OS + Android phone assistant scaffold.

## What it does

- **Wear app (`:wear`)**
  - Captures speech using the system recognizer
  - Sends text requests over the Wear OS Data Layer on `/ai/request`
  - Listens for `/ai/response`
  - Reads responses aloud with Text-to-Speech

- **Phone app (`:mobile`)**
  - Listens for Wear OS requests in a `WearableListenerService`
  - Processes requests on background coroutines
  - Keeps a rolling local chat history window
  - Sends responses back to the watch on `/ai/response`

## Current inference mode

The phone module currently ships with a lightweight offline fallback engine so the full request/response pipeline works now.

The code is structured so you can replace `OfflineFallbackEngine` with a LiteRT / ExecuTorch-backed implementation later without changing the watch app or the message paths.

## Build

```powershell
cd C:\Users\yagiz\AndroidStudioProjects\Wearableai
.\gradlew.bat :wear:assembleDebug :mobile:assembleDebug
```

## Test

```powershell
cd C:\Users\yagiz\AndroidStudioProjects\Wearableai
.\gradlew.bat :mobile:testDebugUnitTest
```

## Local communication paths

- Request: `/ai/request`
- Response: `/ai/response`

## Notes

- The system is designed to work without cloud services.
- The recognizer on the watch prefers offline speech recognition when the device provides it.
- The phone-side history window is intentionally small to reduce RAM pressure.

