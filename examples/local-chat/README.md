# Local Chat

A standalone Android app that uses the **published**
`org.experimentalmachines:execuserve-client:0.1.0` from Maven Central.
It does not depend on the library source in this checkout.

## Run it

Install [ExecuServe](https://github.com/ExperimentalMachines/execuserve) and a chat model
on an Android 12+ phone or emulator. Create an API key in **Hosting → Keys**.

From the repository root, with JDK 17 and Android SDK 36 installed:

```sh
./gradlew -p examples/local-chat assembleDebug
adb -s DEVICE install -r examples/local-chat/build/outputs/apk/debug/execuserve-local-chat-debug.apk
adb -s DEVICE shell am start -n org.experimentalmachines.execuserve.demo/.MainActivity
```

Tap **Start ExecuServe**, approve its confirmation, paste the key, and send a message.
Follow-ups include the conversation history. **Stop** cancels a running response;
**New conversation** clears the history. The key stays in memory and is masked on screen.

The app uses the server address returned by ExecuServe. Its network security configuration
allows HTTP only on loopback, using the configuration shipped in the library.

## Verify the released client

The UI test uses the app's actual controls and a real model: discovery, declining and
approving startup, answers, cache reuse, cancellation, invalid-key errors, and recovery.
It expects the Qwen3 0.6B export used in the [recorded run](../../docs/results/2026-11-27-published-app.md).

With ExecuServe **stopped**, and a valid key saved in a private file:

```sh
./gradlew -p examples/local-chat assembleDebug assembleDebugAndroidTest
adb -s DEVICE install -r examples/local-chat/build/outputs/apk/debug/execuserve-local-chat-debug.apk
adb -s DEVICE install -r examples/local-chat/build/outputs/apk/androidTest/debug/execuserve-local-chat-debug-androidTest.apk
python3 examples/local-chat/run-ui-test.py --serial DEVICE --key-file /private/path/device-key
```

Logs and screenshots are saved under `test-model/local-chat-ui/` (ignored by Git).
The runner checks instrumentation results rather than trusting adb's exit status.
