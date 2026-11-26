# ExecuServe client for Android

**Use the model ExecuServe is serving on this phone from your own Android app.**

[ExecuServe](https://github.com/ExperimentalMachines/execuserve) keeps an ExecuTorch model
loaded on the phone and answers the OpenAI and Anthropic APIs on `127.0.0.1`. Your app does
not load a model, link a runtime or ship weights: it calls ExecuServe. This library covers
what an app needs around those calls:

- **Find it.** Is ExecuServe installed? (Package visibility is declared for you.)
- **Start it.** Open ExecuServe's start confirmation and get the address back once it listens.
- **Call it.** Models, load and unload, status, text chat and streamed text chat, with
  ExecuServe's extras typed: `cached_tokens`, `timings`, prompt progress, reasoning kept
  apart from the answer, and errors with ExecuServe's codes (`invalid_api_key`,
  `model_not_found`, `context_length_exceeded`, ...).

[![Showcase: an ordinary app streaming answers from the model ExecuServe serves on the same phone](docs/media/execuserve-client-showcase-preview.gif)](docs/media/execuserve-client-showcase.mp4)

**[Watch the one-minute showcase](docs/media/execuserve-client-showcase.mp4)** (1080p, 64 s),
filmed on a Snapdragon 8 Elite phone with airplane mode on: the client sample asks ExecuServe
to start, the person approves, and answers stream in from the phone's own model, each step beside
the client code that does it. [How it was made](docs/showcase.md).

It is a thin layer over OkHttp (the transport, internal to the library) and
kotlinx.serialization. If your app already uses an OpenAI SDK, keep it and point it at
`client.openAiBaseUrl` with the same key; the tests below check that OpenAI's own Java SDK
works that way.

Not in this library:

- **Inference in your process.** That is the shape of Qualcomm's GenieX or Google's LiteRT-LM,
  not of a shared server.
- **Choosing CPU, GPU or NPU.** An ExecuServe model's file decides that; `ModelInfo.backend` says which.
- **Getting a key without the person copying it.** ExecuServe has a pairing flow for its
  browser chat (`/pair`); this client does not implement it.
- **Tools, images, the Responses and Messages APIs.** Use an OpenAI or Anthropic SDK for those.

## Setup

The library is not on Maven yet. Include the `client` module as a Gradle project, and its
dependencies come with it: `androidx.activity` and `kotlinx-coroutines-core` (both in its API),
`kotlinx-serialization-json` and OkHttp 4.12 (internal; 4.12 is the version OpenAI's Java SDK
uses). A bare AAR from `./gradlew :client:assembleRelease` carries no dependency metadata, so
with one you add those four yourself. Android 12 (API 31) or later, as ExecuServe.

**One manifest line is yours to add.** ExecuServe speaks plain HTTP on loopback, Android
refuses cleartext for apps targeting API 28+, and a library cannot allow it for you:

```xml
<application android:networkSecurityConfig="@xml/execuserve_network_security_config" ...>
```

The file ships in the library and opens `127.0.0.1` and `localhost` only. If you already have
a network security config, copy its `domain-config` into yours. Without it, every call fails
with an `IOException` that says so, except `isUp()`, which returns false.

**A key.** The person creates one in ExecuServe (Hosting, Keys) and pastes it into your app.
Every model, chat and status call needs one, loopback included, because any app with
`INTERNET` can reach `127.0.0.1`; `isUp()` (`/health`) does not.

## Use

```kotlin
// In an Activity. Installed? If not, ExecuServe.installIntent() opens its Play Store page.
if (!ExecuServe.isInstalled(this)) { startActivity(ExecuServe.installIntent()); return }

var client = ExecuServe.localClient(apiKey)                    // http://127.0.0.1:8080

// Not running? Ask. When ExecuServe is stopped it shows the person a confirmation; when it
// is already running it answers at once. The answer arrives in this callback, later: make
// the calls that need the server here, not after launch().
val start = registerForActivityResult(StartExecuServe()) { result ->
    when (result) {
        is StartResult.Running -> {
            // The address ExecuServe reports (its port is the person's setting); null when it
            // was already running, in which case keep the address you had.
            result.openAiBaseUrl?.let { client = ExecuServeClient(it, apiKey) }
            lifecycleScope.launch { ask(client) }
        }
        is StartResult.NotStarted -> showError(result.reason ?: "ExecuServe was not started")
    }
}

lifecycleScope.launch { if (client.isUp()) ask(client) else start.launch(null) }

suspend fun ask(client: ExecuServeClient) {
    val model = client.models().first { "chat" in it.capabilities }
    client.chatStream(
        ChatRequest(model.id, listOf(ChatMessage.user("What is the capital of France?")), maxTokens = 256),
    ).collect { event ->
        when (event) {
            is ChatEvent.Content -> append(event.text)
            is ChatEvent.Reasoning -> showThinking(event.text)       // when the model thinks (see Reasoning)
            is ChatEvent.PromptProgress -> showProgress(event)       // only with reportProgress = true
            is ChatEvent.Finished -> Unit
            is ChatEvent.Completed -> log(event.usage, event.timings)
        }
    }
}
```

**Conversations.** ExecuServe keeps none: send the whole history each time. Each loaded model
keeps the cache of its last exchange, marked with the key that made it, so a follow-up from the
same key that extends that exchange can skip re-reading it (`Usage.cachedTokens` says how many
tokens it reused). Another key's request or an unload in between replaces that cache.

**Reasoning.** With `thinking` left null, Qwen3 and SmolLM3 follow ExecuServe's setting, which
is off unless the person changed it. Pass `thinking = true` (or `false`) to decide per request;
the thinking arrives as `ChatEvent.Reasoning`, before the answer.

**Cancelling.** Cancel the coroutine (or stop collecting) and the call returns at once and any
open connection closes, even in the middle of a read and even with every IO thread busy;
ExecuServe then stops the model. A stream that fails still hands the collector every event
that arrived before the failure, then throws it.

**What calls throw:**

| Exception | When |
|---|---|
| `ExecuServeException` | ExecuServe answered with an error. Branch on `code`; `isRetryable` covers rate limits, an overloaded or hot server, its per-request deadline and a client it dropped as too slow, `retryAfterSeconds` its `Retry-After`. An error inside a stream has `afterStreamStarted = true`, the stream's status 200 and no `Retry-After`. |
| `ExecuServeUnreachableException` | Nothing listens at the address: ExecuServe is stopped or on another port. |
| `ExecuServeProtocolException` | The answer was not ExecuServe's JSON; a required field was missing or of the wrong type (a chat's choices, message, content, finish reason and usage counts; a stream chunk's choices and delta; a model's id; a status's lane, admission and resident list); or a stream closed before its finish and usage (the server failed after the reply began). Optional fields (a reply's `id` and `model`, `timings`) default when absent or malformed, and fields the client does not read are ignored. |
| another `IOException` | A timeout, a reset, or the missing network security config. |
| `CancellationException` | You cancelled. |

**With an OpenAI SDK instead:**

```kotlin
val openai = OpenAIOkHttpClient.builder()
    .baseUrl(client.openAiBaseUrl)   // http://127.0.0.1:8080/v1
    .apiKey(apiKey)
    .build()
```

ExecuServe-only request fields go in as extra body properties, for example
`putAdditionalBodyProperty("chat_template_kwargs", JsonValue.from(mapOf("enable_thinking" to false)))`.

## Speed

Measured from an app's process through this library, on a Snapdragon 8 Elite reference phone
with the test model (Qwen3 0.6B, CPU, 4-bit weights, fp32 KV cache), streamed, greedy, 256-token
replies, phone cooled to thermal status 0 before each request:

| Prompt | First token | Decode | Whole 256-token reply |
|---|---|---|---|
| 32 tokens | 40 ms | 92 tok/s | 2.8 s |
| ~500 tokens | 0.68 s | 51 tok/s | 5.7 s |
| ~1,430 tokens | 2.5 s | 27 tok/s | 12.2 s |
| a follow-up extending a ~1,370-token turn (1,375 tokens cached) | 86 ms | | |

The library and HTTP add 3 to 5 ms per request. Speed depends on the model, its export and the
phone far more than on this client; see [the measurement](docs/results/2026-11-27-sm8750-latency.md)
for method, raw data, heat, and an ExecuServe counting problem found on the way. Run it on
your own phone with `scripts/bench-on-phone.sh --model <id>` after `scripts/test-on-phone.sh`.

## Tests

- **Host:** `./gradlew :client:testDebugUnitTest`, 30 tests against canned answers on a local
  port, with real sockets and real time. Requests and replies; streams; cancelling before
  headers, during a silent stream and during a stream of keep-alives (each cancelled once the
  server signals it reached that state; the keep-alive case also checks the server sees the
  client go); cancelling with every IO thread busy, shown busy by a probe task that cannot run
  (the request, still queued, is then never sent); 200 races between completion and
  cancellation, with both outcomes required to occur; a slow collector still getting every
  event before an error or a cut-off; streams cut off or ended without usage; answers and
  stream chunks missing required fields or carrying them with the wrong type (and a valid
  tools-only reply with null content accepted); retry classification; encoded model ids;
  address validation. The cancellation and delivery tests depend on timing; they have passed
  on every run so far. The saturation test adds blockers until a probe task can no longer run,
  whatever the IO pool's size, and the race test sweeps the cancel delay until it has seen both
  outcomes.
- **Public API:** `./gradlew :consumer-check:compileDebugKotlin` compiles a module that depends
  on `:client` alone and uses its API as an app does; with `androidx.activity` made
  `implementation` it stops compiling, which is the point.
- **On a phone:** `scripts/test-on-phone.sh --model Model.pte [--serial S] [--execuserve app.apk]`
  pushes a reasoning chat model (Qwen3 or SmolLM3), starts ExecuServe with a key, then runs the
  sample app's instrumented tests from the sample's own process, as any app would call it:
  discovery, model detail by id and alias, unload and load, a greedy answer and a cached second
  turn, a stream in order (progress, thinking, answer, finish, usage), cancelling mid-reply and
  just after ExecuServe reports it is reading a long prompt, refusals by code, OpenAI's Java
  SDK, the sample screen, and the start confirmation tapped through. It passes a run only when
  adb exited 0, there is exactly one final result and it is success, no test errored, failed
  or was skipped, the tests that started and passed are exactly the class's `@Test` methods,
  and the summary agrees; it keeps each run's full output. It drives everything over adb and the phone's own `nc`, so a phone in
  a device cloud behind a tunnel works (`ANDROID_ADB_SERVER_PORT` set to the tunnel's port).
  The tests assume the default port and one model family's answers; see the results' limits.

Results: [tests, 26 November 2026](docs/results/2026-11-26-sm8750.md), a Snapdragon 8 Elite
phone (Android 16) and an Android 12 emulator, plus a second phone unit
([logs](docs/results/2026-11-27-sm8750-unit2-suite/)); [speed and latency, 27 November
2026](docs/results/2026-11-27-sm8750-latency.md). All with raw logs.

## Layout

- `client/`: the library.
- `consumer-check/`: compiles the public API with nothing but `:client`.
- `sample/`: a one-screen app that uses it, and the on-phone tests.
- `scripts/test-on-phone.sh`: the on-phone tests; `scripts/check_run.py` decides whether a run passed.
- `scripts/bench-on-phone.sh`: speed and latency (`LatencyBenchmark`), summarised by `scripts/summarize_bench.py`.
- `docs/results/`: what each run measured, with its raw output.
- `docs/showcase.md`, `docs/media/`: the showcase video; `scripts/showcase/` records and edits it.

## License

Apache-2.0. Models keep their own licenses.
