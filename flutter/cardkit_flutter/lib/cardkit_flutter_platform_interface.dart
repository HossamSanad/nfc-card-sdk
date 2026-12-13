import 'package:flutter/foundation.dart';
import 'package:plugin_platform_interface/plugin_platform_interface.dart';

import 'src/messages.g.dart';

/// What a platform implementation of this plugin provides.
abstract class CardkitFlutterPlatform extends PlatformInterface {
  CardkitFlutterPlatform() : super(token: _token);

  static final Object _token = Object();

  static CardkitFlutterPlatform _instance = PigeonCardkitFlutter();

  static CardkitFlutterPlatform get instance => _instance;

  static set instance(CardkitFlutterPlatform instance) {
    PlatformInterface.verifyToken(instance, _token);
    _instance = instance;
  }

  Future<List<TlvEntryMessage>> parseTlv(Uint8List data, int maxDepth);

  Future<CardScanMessage> scanSimulatedCard();
}

/// The implementation used on Android and iOS: calls the native side through Pigeon.
class PigeonCardkitFlutter extends CardkitFlutterPlatform {
  PigeonCardkitFlutter({@visibleForTesting CardKitHostApi? api})
    : _api = api ?? CardKitHostApi();

  final CardKitHostApi _api;

  @override
  Future<List<TlvEntryMessage>> parseTlv(Uint8List data, int maxDepth) =>
      _api.parseTlv(data, maxDepth);

  @override
  Future<CardScanMessage> scanSimulatedCard() => _api.scanSimulatedCard();
}
