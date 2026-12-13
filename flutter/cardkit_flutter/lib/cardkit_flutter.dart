/// Dart API of CardKit: BER-TLV decoding and card reading through the native SDK.
library;

import 'package:flutter/services.dart';

import 'cardkit_flutter_platform_interface.dart';
import 'src/messages.g.dart';

/// A BER-TLV data object.
class Tlv {
  const Tlv.primitive(this.tag, Uint8List this.value) : children = const [];

  const Tlv.constructed(this.tag, this.children) : value = null;

  /// The tag bytes read as one big-endian number, for example `0x9F26`.
  final int tag;

  /// The value of a primitive object; `null` for a constructed one.
  final Uint8List? value;

  /// The nested objects of a constructed object; empty for a primitive one.
  final List<Tlv> children;

  bool get isConstructed => value == null;

  /// The tag in upper-case hexadecimal, for example `9F26`.
  String get tagHex => tag.toRadixString(16).toUpperCase().padLeft(tag > 0xFF ? 4 : 2, '0');

  /// The first object with [tag], looking at this object and then depth-first through
  /// everything nested in it.
  Tlv? find(int tag) {
    if (this.tag == tag) return this;
    for (final child in children) {
      final found = child.find(tag);
      if (found != null) return found;
    }
    return null;
  }
}

/// The bytes given to [CardKit.parseTlv] are not valid BER-TLV.
class MalformedTlvException implements Exception {
  const MalformedTlvException(this.message, this.offset);

  final String message;

  /// Position of the offending byte, when the decoder reported one.
  final int? offset;

  @override
  String toString() => 'MalformedTlvException: $message';
}

/// One command sent to a card and its answer.
class ApduExchange {
  const ApduExchange(this.command, this.response, this.duration);

  final Uint8List command;
  final Uint8List response;
  final Duration duration;
}

/// One record read from a card.
class CardRecord {
  const CardRecord(this.sfi, this.number, this.content);

  final int sfi;
  final int number;
  final Uint8List content;
}

/// Everything read from one application on a card.
class CardScan {
  const CardScan(this.aid, this.selectResponse, this.records, this.trace);

  final Uint8List aid;
  final Uint8List selectResponse;
  final List<CardRecord> records;

  /// The protocol trace. It holds everything exchanged with the card: show it in debugging
  /// tools only.
  final List<ApduExchange> trace;
}

class CardKit {
  const CardKit();

  /// Decodes a sequence of BER-TLV data objects with the platform's native decoder.
  ///
  /// [maxDepth] is how many constructed objects may be nested inside each other.
  /// Throws [MalformedTlvException] if [data] is not valid BER-TLV.
  Future<List<Tlv>> parseTlv(Uint8List data, {int maxDepth = 8}) async {
    final List<TlvEntryMessage> entries;
    try {
      entries = await CardkitFlutterPlatform.instance.parseTlv(data, maxDepth);
    } on PlatformException catch (error) {
      if (error.code != 'malformed') rethrow;
      final details = error.details;
      throw MalformedTlvException(error.message ?? 'malformed data', details is int ? details : null);
    }
    return buildTlvTree(entries);
  }

  /// Reads the simulated card that ships with the native SDK. Works on any device and in
  /// emulators, with no NFC involved.
  Future<CardScan> scanSimulatedCard() async {
    final scan = await CardkitFlutterPlatform.instance.scanSimulatedCard();
    return CardScan(
      scan.aid,
      scan.selectResponse,
      [for (final record in scan.records) CardRecord(record.sfi, record.number, record.content)],
      [
        for (final exchange in scan.trace)
          ApduExchange(exchange.command, exchange.response, Duration(microseconds: exchange.microseconds)),
      ],
    );
  }
}

/// Rebuilds the tree from the flat, document-order list the native side sends: an entry's
/// children are the entries that follow it with a greater depth.
List<Tlv> buildTlvTree(List<TlvEntryMessage> entries) {
  var index = 0;

  List<Tlv> level(int depth) {
    final result = <Tlv>[];
    while (index < entries.length && entries[index].depth == depth) {
      final entry = entries[index++];
      result.add(
        entry.constructed ? Tlv.constructed(entry.tag, level(depth + 1)) : Tlv.primitive(entry.tag, entry.value),
      );
    }
    return result;
  }

  return level(0);
}
