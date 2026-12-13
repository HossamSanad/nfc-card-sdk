import 'package:cardkit_flutter/cardkit_flutter.dart';
import 'package:flutter/material.dart';

void main() => runApp(const ExampleApp());

String hex(List<int> bytes) => bytes.map((b) => b.toRadixString(16).toUpperCase().padLeft(2, '0')).join(' ');

/// A scan with its TLV content decoded, ready to show.
class DecodedScan {
  DecodedScan(this.scan, this.label, this.sections);

  final CardScan scan;
  final String label;

  /// Title and decoded content of the answer to SELECT and of every record.
  final List<(String, List<Tlv>)> sections;
}

class ExampleApp extends StatefulWidget {
  const ExampleApp({super.key});

  @override
  State<ExampleApp> createState() => _ExampleAppState();
}

class _ExampleAppState extends State<ExampleApp> {
  static const _cardKit = CardKit();

  DecodedScan? _result;
  String? _error;

  Future<void> _scan() async {
    try {
      final scan = await _cardKit.scanSimulatedCard();
      final fci = await _cardKit.parseTlv(scan.selectResponse);
      final sections = <(String, List<Tlv>)>[('Answer to SELECT', fci)];
      for (final record in scan.records) {
        sections.add(('File ${record.sfi}, record ${record.number}', await _cardKit.parseTlv(record.content)));
      }
      // Tag 50 is the application label.
      final label = fci.map((t) => t.find(0x50)).nonNulls.firstOrNull?.value;
      setState(() {
        _result = DecodedScan(scan, label == null ? hex(scan.aid) : String.fromCharCodes(label), sections);
        _error = null;
      });
    } on Exception catch (error) {
      setState(() => _error = error.toString());
    }
  }

  @override
  Widget build(BuildContext context) {
    final result = _result;
    return MaterialApp(
      theme: ThemeData(colorSchemeSeed: const Color(0xFF0F766E), brightness: Brightness.dark),
      home: Scaffold(
        appBar: AppBar(title: const Text('CardKit Flutter example')),
        body: ListView(
          padding: const EdgeInsets.all(16),
          children: [
            FilledButton(
              key: const Key('scan'),
              onPressed: _scan,
              child: const Text('Read simulated card'),
            ),
            if (_error != null) Padding(padding: const EdgeInsets.only(top: 16), child: Text(_error!)),
            if (result != null) ...[
              const SizedBox(height: 16),
              Text(result.label, key: const Key('label'), style: Theme.of(context).textTheme.headlineSmall),
              for (final (title, objects) in result.sections) ...[
                const SizedBox(height: 16),
                Text(title, style: Theme.of(context).textTheme.labelLarge),
                for (final object in objects) TlvView(object, depth: 0),
              ],
              const SizedBox(height: 16),
              Text(
                'Protocol trace · ${result.scan.trace.length} exchanges',
                key: const Key('trace-title'),
                style: Theme.of(context).textTheme.labelLarge,
              ),
              for (final exchange in result.scan.trace)
                Padding(
                  padding: const EdgeInsets.only(top: 8),
                  child: Text(
                    '» ${hex(exchange.command)}\n« ${hex(exchange.response)}',
                    style: const TextStyle(fontFamily: 'monospace', fontSize: 12),
                  ),
                ),
            ],
          ],
        ),
      ),
    );
  }
}

/// One data object and, indented below it, the objects nested in it.
class TlvView extends StatelessWidget {
  const TlvView(this.tlv, {required this.depth, super.key});

  final Tlv tlv;
  final int depth;

  @override
  Widget build(BuildContext context) {
    final value = tlv.value;
    return Padding(
      padding: EdgeInsets.only(left: depth * 16.0, top: 4),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Text(
            value == null ? tlv.tagHex : '${tlv.tagHex}  ${hex(value)}',
            style: const TextStyle(fontFamily: 'monospace', fontSize: 13),
          ),
          for (final child in tlv.children) TlvView(child, depth: depth + 1),
        ],
      ),
    );
  }
}
