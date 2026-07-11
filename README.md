# Aamu Livechat for Android

Headless Aamu Livechat protocol client for Android. The library manages the
WebSocket connection, sessions, reconnects, heartbeat, Email fallback and
typed events. It contains no UI.

Protocol compatibility: **Aamu Livechat client protocol 1.0.0**.

## Requirements

- Android 6.0 / API 23 or newer
- Java 17 toolchain
- Internet permission (included in the library manifest)

## Development dependency

Until a Maven repository is available, include the project as a Gradle module.
The future Maven coordinates are `app.aamu:aamu-livechat:0.1.0`.

## Usage

```kotlin
val client = LivechatClient(
    config = LivechatConfig(host = "your-tenant", pid = "your-widget"),
    sessionStore = SharedPreferencesSessionStore(context)
)

lifecycleScope.launch {
    client.state.collect { state ->
        // Bind protocol state to your own UI/state management.
    }
}

lifecycleScope.launch {
    client.events.collect { event ->
        when (event) {
            is LivechatEvent.Message -> showMessage(event.message)
            is LivechatEvent.MessageHistory -> showHistory(event.messages)
            else -> Unit
        }
    }
}

client.username = "Ada"
client.userEmail = "ada@example.com"
client.connect()
client.startChat("Hei")
client.sendMessage("Tarvitsen apua")
```

Call `disconnect()` when the owning foreground lifecycle stops and `connect()`
when it starts again. Call `close()` when the client is permanently discarded.
The protocol does not provide background push notifications.

Email fallback is available through the suspending `sendEmail` function.
`requestUploadUrls` serializes signed URL requests because protocol 1.0 has no
correlation ID. File selection and UI remain the host application's concern.

## Build and test

```sh
./gradlew :livechat:testDebugUnitTest :livechat:assembleRelease
```

## License

Copyright 2026 Aamu.app

Licensed under the Apache License, Version 2.0. See [LICENSE](LICENSE).
