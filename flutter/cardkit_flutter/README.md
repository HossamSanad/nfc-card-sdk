# cardkit_flutter

Flutter plugin for the CardKit SDK in this repository. Dart calls the native SDK on each
platform: the Kotlin library on Android, the Swift package (and through it the Rust TLV
decoder) on iOS.

```dart
const cardKit = CardKit();

final tree = await cardKit.parseTlv(bytes);          // throws MalformedTlvException
final label = tree.first.find(0x50)?.value;

final scan = await cardKit.scanSimulatedCard();      // records and the protocol trace
```

## What it covers

| Dart API | Android | iOS |
| --- | --- | --- |
| `parseTlv` | `Tlv.parse` from `cardkit-core` | `TLV.parse` from the `CardKit` package, decoded in Rust |
| `scanSimulatedCard` | `CardScanner` over the SDK's `SimulatedCard` | `CardScanner` over the package's `SimulatedCard` |

Reading a real card over NFC and the device key are not exposed to Dart yet; the native SDKs
have them (`NfcCardReader`, `NFCCardSession`, `KeystoreSigner`).

## How the two sides stay in step

`pigeon/messages.dart` defines the messages and the host interface once. Pigeon generates
the Dart, Kotlin and Swift code from it, so a name or type cannot differ between them. After
changing it:

```
dart run pigeon --input pigeon/messages.dart
```

TLV trees cross the channel as a flat list in document order, each entry with its depth, and
`buildTlvTree` rebuilds the tree in Dart. That is the same shape the Rust decoder uses across
its own FFI boundary.

## Build and test

The plugin takes the SDK from where a local build puts it:

```
./gradlew publishToMavenLocal        # in the repository root, for Android
swift/build-xcframework.sh           # in the repository root, for iOS
```

Then, in this directory:

```
flutter test                                   # Dart unit tests
cd example && flutter test integration_test    # on a running emulator or simulator
```

The integration tests have been run on an Android 16 emulator and an iOS simulator. An app
that uses the plugin on Android needs `mavenLocal()` in its repositories until the SDK is
published; see `example/android/build.gradle.kts`.
