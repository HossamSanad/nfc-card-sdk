# nfc-card-sdk

An SDK for talking to ISO/IEC 7816 smart cards over NFC and for binding a device to a
backend with an Android Keystore key (StrongBox when the device has one; software-backed in
every test so far). Kotlin first, with a shared Rust decoder, a Swift package and a Flutter
plugin.

<p>
  <img src="docs/screenshots/card.png" width="250" alt="The app after reading the simulated card: its label and the decoded data objects of the answer to SELECT and of the first record">
  <img src="docs/screenshots/trace.png" width="250" alt="The protocol trace: each command sent to the card and the bytes it answered with">
  <img src="docs/screenshots/device-key.png" width="250" alt="The device key screen: a Keystore key, its protection level, and a successful proof of possession to the verifier">
</p>

<sub>The showcase app on an Android 16 emulator, reading the simulated card and proving
possession of a Keystore key to the verifier running in Docker.</sub>

## Modules

| Path | Language | What it is |
| --- | --- | --- |
| `core` | Kotlin/JVM | APDU and BER-TLV codecs, a card channel, a card scanner, a simulated card. No runtime dependencies. |
| `cardkit-android` | Kotlin/Android | NFC reader transport, host card emulation, and a signing key in the Android Keystore or StrongBox. |
| `app` | Kotlin, Jetpack Compose | Showcase app: reads a card and shows its data and the protocol trace; creates a device key and proves it to the verifier. |
| `rust/cardkit-tlv` | Rust | The BER-TLV decoder again: zero-copy, no recursion, no `unsafe`, no dependencies. |
| `rust/cardkit-ffi` | Rust | UniFFI interface that exposes the decoder to Kotlin and Swift. |
| `core-native` | Kotlin/JVM | The Rust decoder behind the `core` types, tested against the Kotlin one. |
| `cardkit-android-native` | Kotlin/Android | The same, cross-compiled with the NDK and packaged as an AAR for arm64 and x86_64. |
| `swift` | Swift | `CardKit` package: APDUs, channel, card scanner, Core NFC transport, TLV through the Rust decoder. |
| `flutter/cardkit_flutter` | Dart, Kotlin, Swift | Flutter plugin over the Kotlin and Swift SDKs, with an example app. See its [README](flutter/cardkit_flutter/README.md). |
| `device-binding` | Kotlin/JVM | `DeviceSigner` abstraction and the REST client that enrols a key and proves possession. |
| `verifier` | Kotlin, Ktor | The REST service on the other end, with a Dockerfile. |

## The card side

```kotlin
val card = simulatedCard {
    application(aid = "F0 00 00 00 01 01", label = "DEMO") {
        record(sfi = 1, number = 1, content = "70 07 5A 05 11 22 33 44 55".hexToBytes())
    }
}

val channel = CardChannel(card, listener = { println(it) })
val fci = channel.transmit(Iso7816.select("F00000000101".hexToBytes())).requireSuccess()
println(Tlv.parse(fci.data).find(Tag(0x50))?.value?.decodeToString())   // DEMO
```

The listener prints the trace:

```
>> 00 A4 04 00 06 F0 00 00 00 01 01 00
<< 6F 10 84 06 F0 00 00 00 01 01 A5 06 50 04 44 45 4D 4F 90 00
```

`CardTransport` is the one interface a platform implements (bytes out, bytes in).
`CardChannel` follows `61xx` with GET RESPONSE and `6Cxx` with a corrected Le, so callers see
the same behaviour from a T=0 contact card and a contactless one. `SimulatedCard` answers in
either style, which is how that is tested.

## One decoder, two implementations

Card data is untrusted input, and the TLV decoder is where it is first interpreted. It exists
twice on purpose:

- in Kotlin (`core`), so the JVM library has no native dependency;
- in Rust (`rust/cardkit-tlv`), shared by Swift and, through `core-native`, by Kotlin.

Both check every read against the end of the enclosing object, limit nesting depth and reject
the indefinite length form. `core-native` runs them side by side on 60,000 inputs (random
bytes, valid trees, and valid trees with one byte changed) and requires the same tree or a
rejection at the same offset.

## The device side

A device enrols the public half of a key whose private half never leaves it, and later proves
it still holds that key by signing a fresh challenge:

```
POST /v1/devices                         public key, optional attestation chain  ->  deviceId
POST /v1/devices/{deviceId}/challenges                                           ->  nonce
POST /v1/challenges/{challengeId}/proof  ECDSA signature                         ->  verified
```

```kotlin
val client = VerifierClient.create("https://verifier.example.com")
val enrolment = client.enroll(signer)            // signer: DeviceSigner
val stillHoldsKey = client.prove(enrolment.deviceId, signer)
```

What the verifier enforces:

- only EC keys on P-256 are enrolled;
- the signed message has a fixed prefix and includes the device identifier, so a signature
  is valid for this protocol and this enrolment only;
- a challenge is used up by the first answer, right or wrong, and expires after two minutes;
- an attestation chain must lead from exactly the enrolled key to a self-signed root, with
  every signature and validity period checked; the answer says whether that root is trusted;
- request bodies are limited to 64 KiB, open challenges to five per device.

What it does not do: persist anything (state is in memory), check certificate revocation,
or read the Android key attestation extension that says whether a key is in a TEE or
StrongBox. `SoftwareSigner` keeps its key in process memory and is for tests. On Android,
`KeystoreSigner` generates the key inside the Keystore (in StrongBox when the device has
one), reports where it lives and returns the attestation chain the platform issued for it.

## On Android

```kotlin
// In an Activity: read whatever card is presented.
val reader = NfcCardReader(this)
override fun onResume() {
    super.onResume()
    reader.start(listener = trace) { channel ->
        val scan = CardScanner.scan(channel, aid)
    }
}
override fun onPause() { super.onPause(); reader.stop() }

// A key that cannot leave the device.
val signer = KeystoreSigner.getOrCreate("device-key")
signer.securityLevel        // STRONGBOX, TRUSTED_ENVIRONMENT or SOFTWARE
```

`CardEmulationService` is the other direction: a subclass makes the phone answer a reader as
a card. The app uses it to emulate the same fictional card it can read, so two phones running
the app can read each other.

The app declares no backup of its data, keeps the card-emulation service behind
`BIND_NFC_SERVICE`, and accepts a plain `http:` verifier address in debug builds only.

## Build and test

| What | Needs | Command |
| --- | --- | --- |
| Everything Gradle builds | JDK 21, Rust (via [rustup](https://rustup.rs)), Android SDK | `./gradlew build` |
| Android tests on a device or emulator | a running emulator | `./gradlew connectedDebugAndroidTest` |
| The same, including the verifier round trip | emulator, Docker | `docker compose up -d --build`, then add `-Pandroid.testInstrumentationRunnerArguments.verifierUrl=http://10.0.2.2:8080` |
| Rust crates | Rust | `cd rust && cargo test` |
| Swift package (the script is needed by the Flutter plugin on iOS) | Xcode, Rust, Apple silicon Mac | `swift/build-xcframework.sh && cd swift && swift test` |
| Flutter plugin, Dart tests | Flutter | `cd flutter/cardkit_flutter && flutter test` |
| Flutter plugin on a device | emulator or simulator, and the two rows marked below | `cd flutter/cardkit_flutter/example && flutter test integration_test` |
| Verifier in Docker | Docker | `docker compose up --build`, then `curl localhost:8080/healthz` |
| API documentation | JDK 21 | `./gradlew dokkaGenerateHtml`, output in `*/build/dokka/html` |
| Install the libraries into `~/.m2` (needed by the Flutter plugin on Android) | as for the build | `./gradlew publishToMavenLocal` |

`./gradlew build` compiles with warnings as errors, runs the JVM tests and Android lint (also
with warnings as errors), and compares the public API of `core` and `device-binding` with the
files in `*/api/`. After changing the API on purpose, record it with
`./gradlew updateKotlinAbi`.

The Android SDK location comes from `ANDROID_HOME` or a `local.properties` file with
`sdk.dir=...`. The NDK version is pinned in `cardkit-android-native/build.gradle.kts` and the
Rust version and targets in `rust/rust-toolchain.toml`.

## Continuous integration

`.github/workflows/ci.yml` builds and tests everything above on Linux and macOS, including
the Android tests on an emulator with the verifier running beside it and the Dart tests of
the Flutter plugin. `codeql.yml` scans the
Kotlin code, `release.yml` publishes the libraries to GitHub Packages when a version tag is
pushed, and Dependabot proposes updates for Gradle, Cargo and the workflows. Actions are
pinned to commit hashes and jobs run with a read-only token unless they publish.

## What has and has not been verified

Run on an Apple silicon Mac with an Android 16 emulator:

- every JVM, Rust, Swift, Dart and Android test, including the app's UI tests and the round
  trip from a Keystore key through REST to the verifier in Docker;
- the Flutter plugin's integration tests on the Android emulator and on an iOS simulator;
- the release build of the app with R8 (it builds; it has not been run).

Run on GitHub Actions, on Linux and macOS runners: the CI and CodeQL workflows, including the
Android tests on an x86_64 emulator with the verifier beside it. The Flutter integration
tests are not part of them, and the release workflow has not run.

Not verified, because it needs hardware that was not available:

- **NFC on a real phone.** `NfcCardReader`, `IsoDepTransport` and `CardEmulationService`
  compile, pass lint and are wired into the app, but the emulator has no NFC, so they have
  never exchanged a byte with a card or a reader.
- **StrongBox and hardware attestation.** The emulator keeps keys in software and issues a
  single self-signed certificate. The fallback from StrongBox is exercised; a real StrongBox
  key and a chain to a Google root are not.
- **Core NFC.** The Swift transport compiles for iOS but has never read a card.

## License

MIT, see [LICENSE](LICENSE).
