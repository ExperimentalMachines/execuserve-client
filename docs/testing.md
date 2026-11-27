# Testing

Run the host checks first. Use a connected device to test the client against a real
ExecuServe instance.

## Host checks

```sh
./gradlew :client:testDebugUnitTest :consumer-check:compileDebugKotlin
```

| Check | What it covers |
|---|---|
| 34 host tests | Requests, streaming, cancellation, errors, redirects, key checks and response validation against a local test server |
| Public API compile | An app can use the public API with only `:client` as its dependency |

These checks do not run a model or require a phone.

## Android integration

You need a connected Android 12+ phone or emulator, `adb`, and ExecuServe installed.
Use a reasoning-capable Qwen3 or SmolLM3 `.pte` chat model with `tokenizer.json` beside it
(or in its parent directory). Model answers are checked, so a different export may fail.

```sh
scripts/test-on-phone.sh --model /path/to/Model.pte
```

Optional flags:

| Flag | Use |
|---|---|
| `--serial S` | Select a device when more than one is connected |
| `--execuserve app.apk` | Install this ExecuServe APK before testing |
| `--out DIR` | Choose where to save the logs |

The script pushes the model, starts ExecuServe on port 8080, installs the sample and runs
**9 integration tests plus 1 start-flow test** from the sample app's process.

| Area | Checks |
|---|---|
| Discovery and startup | Find ExecuServe, request confirmation and receive its address |
| Model management | Find models by id or alias; load and unload |
| Chat | Answers, cached follow-ups, ordered streaming and reasoning |
| Cancellation and errors | Cancel during a reply or prefill; check refusal codes |
| Compatibility | OpenAI Java SDK text chat and the sample screen |

Logs go to `test-model/runs/<UTC time>/` by default. Failed, missing, skipped or crashed tests
make the script exit non-zero.

For a device-cloud tunnel, set `ANDROID_ADB_SERVER_PORT` to the tunnel's local adb port.

## Recorded results

The recorded host run passed all 34 tests. Both a Snapdragon 8 Elite phone (Android 16) and
an Android 12 emulator passed the Android suite; it also passed on a second phone unit.

- [Results, limits and per-test observations](results/2026-11-26-sm8750.md)
- [Second phone unit's raw logs](results/2026-11-27-sm8750-unit2-suite/)
- [Separate speed and latency study](results/2026-11-27-sm8750-latency.md)
- [Published Maven Central release in a standalone app](results/2026-11-27-published-app.md):
  8 UI checkpoints passed on an offline Android 12 emulator.

Coverage is limited to one Qwen3 export and OpenAI's Java SDK text chat. Android 12 was tested
on an emulator. Other SDKs, model families and non-default ports are not established by
these runs.

<details>
<summary>Host edge cases and test-run validation</summary>

Host tests use real sockets and timers with canned responses. They cover:

- Cancellation before headers, during silent reads and keep-alives, with a saturated IO
  pool, and racing with completion.
- Buffered events reaching a slow collector before a stream error or truncation.
- Missing or incorrectly typed response fields, missing stream usage, and a valid
  tools-only reply with null content.
- Retry classification, encoded model ids and server-address validation.

The cancellation and delivery cases depend on timing. The saturation test adds blockers
until a probe cannot run; the race test sweeps cancellation delays until both outcomes occur.

The consumer check compiles a module that depends only on `:client`. Hiding a dependency
needed by the public API makes that check fail.

[`check_run.py`](../scripts/check_run.py) checks the full instrumentation log: adb must exit
successfully, exactly one final result must indicate success, the started and passed test
names must match the class's `@Test` methods, and the summary must agree. Errors, failures,
skips, missing results and duplicate final results are rejected. The
[recorded results](results/2026-11-26-sm8750.md) preserve the validation cases and raw logs.

</details>
