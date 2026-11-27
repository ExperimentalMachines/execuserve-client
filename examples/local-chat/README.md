# Local Chat

A complete Android chat app on the **published**
`org.experimentalmachines:execuserve-client:0.1.1` from Maven Central. It does not depend on
the library source in this checkout. The model runs in [ExecuServe](https://github.com/ExperimentalMachines/execuserve);
this app finds it, starts it, lists its models, and streams answers from the one you choose.
It is one of possibly many apps using the same ExecuServe, and is built to stay out of the
others' way ([below](#sharing-execuserve)).

<img src="../../docs/results/2026-11-27-local-chat-0.2/04-models.png" width="260" alt="Model picker">
<img src="../../docs/results/2026-11-27-local-chat-0.2/05-paris.png" width="260" alt="A streamed answer with its timings">

| | What it does | Client calls |
|---|---|---|
| **Setup** | Start ExecuServe (it asks you first), paste a key, choose a model | `ExecuServe.isInstalled`, `StartExecuServe`, `isUp` |
| **Server line** | Serving, answering, loading, paused because the phone is hot, stopped, key refused | `status()`, polled while the screen is visible |
| **Models** | Every installed model: lab, CPU/GPU/NPU, size, window, in memory or not, reasoning and tools. Choose the one this app asks | `models()` |
| **Chat** | A streamed conversation, Stop, New chat, Try again; time to first token, speed and cached tokens under each answer | `chatStream()` with the whole history |
| **Think first** | For models that reason (Qwen3, SmolLM3): thinking streams in its own panel above the answer | `ChatRequest.thinking`, `ChatEvent.Reasoning` |
| **Settings** | ExecuServe's port, key (Forget key), system prompt, temperature, longest reply | `ChatRequest` |

The key is kept in the app's private storage and excluded from backups (`allowBackup="false"`).
A key with spaces, control characters or non-ASCII characters is refused before it is saved.
Light and dark follow the system; colours and type are ExecuServe's own (IBM Plex, [OFL](src/main/assets/licenses/IBM-Plex-OFL.txt)).

## Sharing ExecuServe

Every app on the phone talks to the same ExecuServe, with its own key, and shares its models,
its memory and its one compute lane. ExecuServe's `load` and `unload` act on all of them: a
model unloaded by one app makes the next request of every other app using it wait for a reload
and lose its cached conversation. ExecuServe lets you decide per key who may do that (Settings →
API keys → Permissions; new keys may not), and Local Chat does not need it. It does only what an
ordinary chat request does:

- **Choosing a model changes nothing on the server.** The first message to it loads it, as
  for any client, and ExecuServe decides what stays in memory. With room for one model (the
  default), that message takes the place of the model in memory; its next user waits while it
  loads again. Memory is managed in ExecuServe itself.
- **It never loads, unloads or stops anything.** It reads status and models, sends chats, and
  cancels only its own.
- **It addresses `127.0.0.1` only.** Settings take a port, not an address, so the key and the
  conversation cannot be pointed at another host. Like every loopback client, it trusts
  whatever listens on that port; the client refuses redirects, so a listener there that is not
  ExecuServe cannot forward a conversation elsewhere.
- **Its polling is read-only and light:** health, status and models every 2.5 s while the
  screen is visible (leaving it cancels a poll in flight), with short timeouts, off
  ExecuServe's compute lane.
- **Give it its own key.** ExecuServe tells clients apart by key: each sees only its own recent
  requests, and a model's cached conversation is reused only by the key that made it. A key
  of its own keeps Local Chat's requests separate and lets you limit or revoke it alone: a new
  key may chat and may not load or unload, and limited to some models, Local Chat lists only
  those.

## Run it

Install ExecuServe and at least one chat model on an Android 12+ phone or emulator (Library →
Browse the catalog). Create an API key in **Settings → API keys**. Then, from the repository root,
with JDK 17 and Android SDK 36:

```sh
./gradlew -p examples/local-chat assembleDebug
adb -s DEVICE install -r examples/local-chat/build/outputs/apk/debug/execuserve-local-chat-debug.apk
```

Open **Local Chat** and follow the three steps on its first screen.

## Verify the released client

The UI test drives the app's own controls against real models: start declined and approved,
key, model list and choice, answers, cache reuse, thinking, cancellation, an unusable key, a
refused key, and recovery. Beside the app it reads ExecuServe's status to check the sharing
rules: the picker offers no load or unload, choosing a model leaves memory exactly as it was
(the same models, loaded at the same moments), and only a message loads a model. It expects ExecuServe **stopped**, with two models
installed: the Qwen3 0.6B export from the [first run](../../docs/results/2026-11-27-published-app.md)
and Qwen2.5 0.5B Instruct (`xnnpack/Qwen2.5-0.5B-Instruct-8da4w-gptq-2k.pte` from
[the catalog](https://huggingface.co/experimentalmachines/Qwen2.5-0.5B-Instruct-ExecuTorch)).

```sh
./gradlew -p examples/local-chat assembleDebug assembleDebugAndroidTest
adb -s DEVICE install -r examples/local-chat/build/outputs/apk/debug/execuserve-local-chat-debug.apk
adb -s DEVICE install -r -t examples/local-chat/build/outputs/apk/androidTest/debug/execuserve-local-chat-debug-androidTest.apk
python3 examples/local-chat/run-ui-test.py --serial DEVICE --key-file /private/path/device-key
```

The runner clears the app's data first, keeps the key out of the log, and checks the
instrumentation result rather than adb's exit status. Logs and screenshots land in
`test-model/local-chat-ui/` (ignored by Git). [Latest run](../../docs/results/2026-11-27-local-chat-0.2.md).
