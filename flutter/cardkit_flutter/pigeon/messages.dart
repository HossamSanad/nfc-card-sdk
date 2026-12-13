// The contract between Dart and the native side. Pigeon generates the Dart, Kotlin and Swift
// code for it, so the three cannot disagree about a name or a type.
//
// Regenerate after a change:  dart run pigeon --input pigeon/messages.dart
import 'package:pigeon/pigeon.dart';

@ConfigurePigeon(
  PigeonOptions(
    dartPackageName: 'cardkit_flutter',
    dartOut: 'lib/src/messages.g.dart',
    kotlinOut:
        'android/src/main/kotlin/io/github/hossamsanad/cardkit_flutter/Messages.g.kt',
    kotlinOptions: KotlinOptions(package: 'io.github.hossamsanad.cardkit_flutter'),
    swiftOut: 'ios/cardkit_flutter/Sources/cardkit_flutter/Messages.g.swift',
  ),
)
/// One BER-TLV data object in document order. A constructed object's children are the
/// entries that follow it with a greater depth.
class TlvEntryMessage {
  TlvEntryMessage(this.tag, this.depth, this.constructed, this.value);
  int tag;
  int depth;
  bool constructed;

  /// Empty for a constructed object.
  Uint8List value;
}

/// One command sent to a card and the bytes it answered with.
class ExchangeMessage {
  ExchangeMessage(this.command, this.response, this.microseconds);
  Uint8List command;
  Uint8List response;
  int microseconds;
}

class RecordMessage {
  RecordMessage(this.sfi, this.number, this.content);
  int sfi;
  int number;
  Uint8List content;
}

class CardScanMessage {
  CardScanMessage(this.aid, this.selectResponse, this.records, this.trace);
  Uint8List aid;
  Uint8List selectResponse;
  List<RecordMessage> records;
  List<ExchangeMessage> trace;
}

@HostApi()
abstract class CardKitHostApi {
  /// Decodes BER-TLV with the platform's decoder. Fails with error code `malformed` and the
  /// offending offset as details if the bytes are not valid.
  List<TlvEntryMessage> parseTlv(Uint8List data, int maxDepth);

  /// Reads the built-in simulated card through the native SDK.
  @async
  CardScanMessage scanSimulatedCard();
}
