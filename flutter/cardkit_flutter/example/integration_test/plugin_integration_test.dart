// Runs on a device or emulator against the real native implementation:
//   flutter test integration_test
import 'dart:typed_data';

import 'package:cardkit_flutter/cardkit_flutter.dart';
import 'package:cardkit_flutter_example/main.dart';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:integration_test/integration_test.dart';

Uint8List fromHex(String text) {
  final digits = text.replaceAll(' ', '');
  return Uint8List.fromList([
    for (var i = 0; i < digits.length; i += 2) int.parse(digits.substring(i, i + 2), radix: 16),
  ]);
}

void main() {
  IntegrationTestWidgetsFlutterBinding.ensureInitialized();
  const cardKit = CardKit();

  testWidgets('the native decoder parses a nested template', (tester) async {
    final tree = await cardKit.parseTlv(fromHex('6F 0E 84 06 F00000000101 A5 04 50 02 4849 5A 01 11'));

    expect(tree.map((t) => t.tag), [0x6F, 0x5A]);
    expect(tree[0].children.map((t) => t.tag), [0x84, 0xA5]);
    expect(String.fromCharCodes(tree[0].find(0x50)!.value!), 'HI');
  });

  testWidgets('malformed input comes back as MalformedTlvException with the offset', (tester) async {
    await expectLater(
      cardKit.parseTlv(fromHex('5A 01 11 30 80')),
      throwsA(isA<MalformedTlvException>().having((e) => e.offset, 'offset', 4)),
    );
  });

  testWidgets('the depth limit reaches the native decoder', (tester) async {
    await expectLater(cardKit.parseTlv(fromHex('E0 02 E0 00'), maxDepth: 1), throwsA(isA<MalformedTlvException>()));
    expect(await cardKit.parseTlv(fromHex('E0 02 E0 00'), maxDepth: 2), hasLength(1));
  });

  testWidgets('scanning the simulated card returns its records and the trace', (tester) async {
    final scan = await cardKit.scanSimulatedCard();

    expect(scan.aid, fromHex('F00000000101'));
    expect(scan.records.map((r) => (r.sfi, r.number)), [(1, 1), (2, 1)]);
    // The first exchange is SELECT by the demo card's identifier.
    expect(scan.trace.first.command, fromHex('00 A4 04 00 06 F0 00 00 00 01 01 00'));
    expect(scan.trace.first.response.sublist(scan.trace.first.response.length - 2), [0x90, 0x00]);
  });

  testWidgets('the example app reads the card and shows its label', (tester) async {
    await tester.pumpWidget(const ExampleApp());
    await tester.tap(find.byKey(const Key('scan')));
    await tester.pumpAndSettle();

    expect(find.text('CARDKIT DEMO'), findsOneWidget);
    await tester.scrollUntilVisible(find.byKey(const Key('trace-title')), 300);
    // SELECT, 2 records, and one refusal for each of the 10 files tried.
    expect(find.text('Protocol trace · 13 exchanges'), findsOneWidget);
  });
}
