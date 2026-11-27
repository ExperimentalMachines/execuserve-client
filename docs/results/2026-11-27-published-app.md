# Published client: standalone app verification

**Passed:** [Local Chat](../../examples/local-chat/) built against
`org.experimentalmachines:execuserve-client:0.1.0` and used a real model through ExecuServe
on an Android 12 emulator. Its separate Gradle project uses Maven Central, with no dependency
on `:client`, a local Maven repository, or a composite build.

One UI instrumentation test exercised eight checkpoints through the app's controls:

| Check | Observed result |
|---|---|
| Discovery | Installed ExecuServe detected |
| Decline startup | Confirmation cancelled; app received the refusal |
| Approve startup | Confirmation accepted; returned loopback address used |
| Stream an answer | France → Paris, with completion and token usage |
| Follow up | Japan → Tokyo; 25 prompt tokens reused |
| Cancel a stream | Partial answer retained; coroutine cancelled before completion |
| Invalid key | Typed HTTP 401 / `invalid_api_key` shown |
| Recover | Valid key restored; next request answered Paris |

The emulator had airplane mode on, Wi-Fi disabled, and no active default network.
ExecuServe 0.1.2 and the app ran in separate processes, communicating on `127.0.0.1:8080`.
The model was Qwen3 0.6B, XNNPACK CPU, 4-bit weights, 2,048-token context.

[Run it yourself](../../examples/local-chat/README.md#verify-the-released-client) ·
[Instrumentation log](2026-11-27-published-app/instrumentation.txt) ·
[App event log](2026-11-27-published-app/app-events.txt) ·
[Environment and artifact hashes](2026-11-27-published-app/environment.txt) ·
[Dependency resolution](2026-11-27-published-app/dependency.txt)

Screens: [confirmation](2026-11-27-published-app/02-confirmation.png) ·
[cached follow-up](2026-11-27-published-app/05-follow-up.png) ·
[cancelled response](2026-11-27-published-app/06-cancelled.png) ·
[invalid key](2026-11-27-published-app/07-invalid-key.png).

<img src="2026-11-27-published-app/08-recovered.png" width="360" alt="Local Chat running on the emulator, showing Paris and completed token usage">

This verifies the released artifact with this model on one API 31 ARM64 emulator.
Emulator timings are diagnostic observations, not phone performance measurements.
