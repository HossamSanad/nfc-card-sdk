
import 'package:cardkit_flutter/cardkit_flutter.dart';
import 'package:cardkit_flutter/cardkit_flutter_platform_interface.dart';
import 'package:cardkit_flutter/src/messages.g.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:plugin_platform_interface/plugin_platform_interface.dart';

Uint8List bytes(List<int> values) => Uint8List.fromList(values);

TlvEntryMessage entry(int tag, int depth, {List<int>? value}) => TlvEntryMessage(
  tag: tag,
  depth: depth,
  constructed: value == null,
  value: bytes(value ?? const []),
);

class FakePlatform with MockPlatformInterfaceMixin implements CardkitFlutterPlatform {
  List<TlvEntryMessage> entries = [];
  Object? error;
  int? receivedMaxDepth;

  @override
  Future<List<TlvEntryMessage>> parseTlv(Uint8List data, int maxDepth) async {
    receivedMaxDepth = maxDepth;
    if (error != null) throw error!;
    return entries;
  }

  @override
  Future<CardScanMessage> scanSimulatedCard() async => CardScanMessage(
    aid: bytes([0xF0, 0x00]),
    selectResponse: bytes([0x6F, 0x00]),
    records: [RecordMessage(sfi: 1, number: 2, content: bytes([0x70, 0x00]))],
    trace: [ExchangeMessage(command: bytes([0x00, 0xA4]), response: bytes([0x90, 0x00]), microseconds: 1500)],
  );
}

void main() {
  group('buildTlvTree', () {
    test('nests entries by depth and returns to outer levels', () {
      // 6F { 84, A5 { 50 } }, 5A
      final tree = buildTlvTree([
        entry(0x6F, 0),
        entry(0x84, 1, value: [0xAA]),
        entry(0xA5, 1),
        entry(0x50, 2, value: [0x48, 0x49]),
        entry(0x5A, 0, value: [0x11]),
      ]);

      expect(tree.map((t) => t.tag), [0x6F, 0x5A]);
      expect(tree[0].isConstructed, isTrue);
      expect(tree[0].children.map((t) => t.tag), [0x84, 0xA5]);
      expect(tree[0].children[1].children.single.value, [0x48, 0x49]);
      expect(tree[1].isConstructed, isFalse);
    });

    test('an empty constructed object has no children and no value', () {
      final tree = buildTlvTree([entry(0x6F, 0), entry(0x5A, 0, value: [])]);
      expect(tree[0].children, isEmpty);
      expect(tree[0].value, isNull);
      expect(tree[1].value, isEmpty);
    });

    test('an empty list gives an empty tree', () {
      expect(buildTlvTree([]), isEmpty);
    });
  });

  group('Tlv', () {
    test('find searches depth-first and returns null when absent', () {
      final tree = buildTlvTree([entry(0x6F, 0), entry(0xA5, 1), entry(0x50, 2, value: [0x41])]);
      expect(tree.single.find(0x50)?.value, [0x41]);
      expect(tree.single.find(0x6F), same(tree.single));
      expect(tree.single.find(0x9F26), isNull);
    });

    test('tagHex pads to whole bytes', () {
      expect(const Tlv.constructed(0x6F, []).tagHex, '6F');
      expect(const Tlv.constructed(0xBF0C, []).tagHex, 'BF0C');
      expect(Tlv.primitive(0x9F02, bytes([])).tagHex, '9F02');
      expect(Tlv.primitive(0xDF8101, bytes([])).tagHex, 'DF8101');
    });
  });

  group('CardKit', () {
    late FakePlatform platform;

    setUp(() {
      platform = FakePlatform();
      CardkitFlutterPlatform.instance = platform;
    });

    test('the default platform implementation is the Pigeon one', () {
      expect(PigeonCardkitFlutter(), isA<CardkitFlutterPlatform>());
    });

    test('parseTlv builds a tree and passes the depth limit on', () async {
      platform.entries = [entry(0x6F, 0), entry(0x84, 1, value: [0x01])];
      final tree = await const CardKit().parseTlv(bytes([0x6F, 0x03, 0x84, 0x01, 0x01]), maxDepth: 3);
      expect(tree.single.children.single.tag, 0x84);
      expect(platform.receivedMaxDepth, 3);
    });

    test('parseTlv turns the native "malformed" error into MalformedTlvException', () async {
      platform.error = PlatformException(code: 'malformed', message: 'value runs past the end', details: 1);
      await expectLater(
        const CardKit().parseTlv(bytes([0x5A, 0x05])),
        throwsA(
          isA<MalformedTlvException>()
              .having((e) => e.offset, 'offset', 1)
              .having((e) => e.message, 'message', 'value runs past the end'),
        ),
      );
    });

    test('parseTlv lets other platform errors through', () async {
      platform.error = PlatformException(code: 'channel-error');
      await expectLater(const CardKit().parseTlv(bytes([])), throwsA(isA<PlatformException>()));
    });

    test('scanSimulatedCard converts the message to the public types', () async {
      final scan = await const CardKit().scanSimulatedCard();
      expect(scan.aid, [0xF0, 0x00]);
      expect(scan.records.single.number, 2);
      expect(scan.trace.single.duration, const Duration(microseconds: 1500));
    });
  });
}
