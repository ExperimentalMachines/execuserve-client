# ExecuServe client for Android

**Use the model ExecuServe is serving on this phone from your own Android app.**

[ExecuServe](https://github.com/ExperimentalMachines/execuserve) keeps an ExecuTorch model
loaded on the phone and answers the OpenAI and Anthropic APIs on `127.0.0.1`. Your app does
not load a model, link a runtime or ship weights: it calls ExecuServe. This library covers
what an app needs around those calls:

- **Find it.** Is ExecuServe installed? (Package visibility is declared for you.)
- **Start it.** Open ExecuServe's start confirmation and get the address back once it listens.
- **Call it.** Models, load and unload, chat and streamed chat, with ExecuServe's extras
  typed: `cached_tokens`, `timings`, prompt progress, reasoning kept apart from the answer,
  and refusals as codes (`invalid_api_key`, `model_not_found`, `context_length_exceeded`, ...).

It is a thin layer: `HttpURLConnection` and `kotlinx.serialization`, no HTTP library, no
OpenAI SDK. If your app already uses an OpenAI SDK, keep it and point it at
`client.openAiBaseUrl` with the same key; the tests below check that OpenAI's own Java SDK
works unchanged.

Not in this library: inference inside your process (that is the shape of Qualcomm's GenieX or
Google's LiteRT-LM, not of a shared server), choosing CPU, GPU or NPU (an ExecuServe model's
file decides that; `ModelInfo.backend` says which), and getting a key without the person
copying it (ExecuServe has no pairing flow yet).

## Setup

The library is not on Maven yet. Include the `client` module, or build the AAR with
`./gradlew :client:assembleRelease`.

**One manifest line is yours to add.** ExecuServe speaks plain HTTP on loopback, Android
refuses cleartext for apps targeting API 28+, and a library cannot allow it for you:

```xml
<application android:networkSecurityConfig="@xml/execuserve_network_security_config" ...>
```

The file ships in the library and opens `127.0.0.1` and `localhost` only. If you already have
a network security config, copy its `domain-config` into yours.

**A key.** The person creates one in ExecuServe (Hosting, Keys) and pastes it into your app.
Every request needs one, loopback included, because any app with `INTERNET` can reach
`127.0.0.1`.

## Use

```kotlin
// Installed? If not, ExecuServe.installIntent() opens its Play Store page.
if (!ExecuServe.isInstalled(context)) startActivity(ExecuServe.installIntent())

// Not running? Ask. ExecuServe always shows the person a confirmation; it never starts on
// another app's say-so.
val start = registerForActivityResult(StartExecuServe()) { result ->
    when (result) {
        is StartResult.Running -> /* listening; result.openAiBaseUrl, or null if it already was */
        is StartResult.NotStarted -> /* declined, or failed: result.reason */
    }
}
val client = ExecuServe.localClient(apiKey)          // http://127.0.0.1:8080
if (!client.isUp()) start.launch(null)

// Which models are installed, and what each can do.
val model = client.models().first { "chat" in it.capabilities }

// A streamed reply.
client.chatStream(
    ChatRequest(model.id, listOf(ChatMessage.user("What is the capital of France?")), maxTokens = 256),
).collect { event ->
    when (event) {
        is ChatEvent.Content -> append(event.text)
        is ChatEvent.Reasoning -> showThinking(event.text)       // only when thinking = true
        is ChatEvent.PromptProgress -> showProgress(event)       // with reportProgress = true
        is ChatEvent.Completed -> log(event.usage, event.timings)
        is ChatEvent.Finished -> Unit
    }
}
```

ExecuServe keeps no conversation: send the whole history each time. It keeps the cache per
key, so a follow-up that extends the last exchange reads only the new tokens
(`Usage.cachedTokens` says how many it reused).

Reasoning models (Qwen3, SmolLM3) do not think unless asked: ExecuServe's default is off.
Pass `thinking = true` for it, and the thinking arrives as `ChatEvent.Reasoning`, apart from
the answer.

Errors are `ExecuServeException` with OpenAI's `code`; `isRetryable` and `retryAfterSeconds`
cover `429` and `503`. Nothing listening is `ExecuServeUnreachableException`.

**With an OpenAI SDK instead:**

```kotlin
val openai = OpenAIOkHttpClient.builder()
    .baseUrl(client.openAiBaseUrl)   // http://127.0.0.1:8080/v1
    .apiKey(apiKey)
    .build()
```

ExecuServe-only request fields go in as extra body properties, for example
`putAdditionalBodyProperty("chat_template_kwargs", JsonValue.from(mapOf("enable_thinking" to false)))`.

## Tests

- **Host:** `./gradlew :client:testDebugUnitTest`. The client against canned ExecuServe
  answers on a local port: requests, replies, streams, errors after a stream began,
  `Retry-After`, nothing listening.
- **On a phone:** `scripts/test-on-phone.sh --model Model.pte [--serial S]` pushes a model,
  starts ExecuServe with a key, then runs the sample app's instrumented tests from the
  sample's own process, as any app would call it: discovery, models and load, a greedy answer
  and a cached second turn, a stream with progress and reasoning, cancellation, typed
  refusals, OpenAI's Java SDK against the same address, the sample screen, and the start
  confirmation tapped through. It drives everything over adb, so a phone in a device cloud
  behind a tunnel works (`ANDROID_ADB_SERVER_PORT` set to the tunnel's port).

First run: [Snapdragon 8 Elite, 26 November 2026](docs/results/2026-11-26-sm8750.md), all 9
on-phone tests and 9 host tests passing.

## Layout

- `client/`: the library.
- `sample/`: a one-screen app that uses it, and the on-phone tests.
- `scripts/test-on-phone.sh`: the on-phone run.
- `docs/results/`: what each on-phone run measured.

## License

Apache-2.0. Models keep their own licenses.
