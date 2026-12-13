import CardKit
import Flutter
import Foundation

/// The iOS side of the plugin: a thin adapter from the Pigeon interface to the CardKit Swift
/// package, whose TLV decoder is the shared Rust implementation.
public class CardkitFlutterPlugin: NSObject, FlutterPlugin, CardKitHostApi {
  // F0... is the range reserved for unregistered identifiers. All content is made up, and it
  // matches the demo card of the Android implementation.
  private static let demoAid = Data([0xF0, 0x00, 0x00, 0x00, 0x01, 0x01])

  public static func register(with registrar: FlutterPluginRegistrar) {
    CardKitHostApiSetup.setUp(binaryMessenger: registrar.messenger(), api: CardkitFlutterPlugin())
  }

  func parseTlv(data: FlutterStandardTypedData, maxDepth: Int64) throws -> [TlvEntryMessage] {
    guard (0...255).contains(maxDepth) else {
      throw PigeonError(code: "invalid-argument", message: "maxDepth must be 0 to 255", details: nil)
    }
    let objects: [TLV]
    do {
      objects = try TLV.parse(data.data, maxDepth: UInt8(maxDepth))
    } catch CardKitError.malformed(let reason, let offset) {
      // The offset travels as the error's details; Dart turns this into MalformedTlvException.
      throw PigeonError(code: "malformed", message: reason, details: offset.map { Int64($0) })
    }
    var entries: [TlvEntryMessage] = []
    for object in objects {
      flatten(object, depth: 0, into: &entries)
    }
    return entries
  }

  /// Document order with depths: the same flat shape the Rust decoder uses across its FFI.
  private func flatten(_ tlv: TLV, depth: Int64, into entries: inout [TlvEntryMessage]) {
    switch tlv {
    case .primitive(let tag, let value):
      entries.append(
        TlvEntryMessage(
          tag: Int64(tag), depth: depth, constructed: false, value: FlutterStandardTypedData(bytes: value)))
    case .constructed(let tag, let children):
      entries.append(
        TlvEntryMessage(
          tag: Int64(tag), depth: depth, constructed: true, value: FlutterStandardTypedData(bytes: Data())))
      for child in children {
        flatten(child, depth: depth + 1, into: &entries)
      }
    }
  }

  func scanSimulatedCard() async throws -> CardScanMessage {
    let trace = Trace()
    let channel = CardChannel(transport: Self.demoCard(), onExchange: { trace.add($0) })
    let scan = try await CardScanner.scan(channel, aid: Self.demoAid)
    return CardScanMessage(
      aid: FlutterStandardTypedData(bytes: scan.aid),
      selectResponse: FlutterStandardTypedData(bytes: scan.selectResponse),
      records: scan.records.map {
        RecordMessage(sfi: Int64($0.sfi), number: Int64($0.number), content: FlutterStandardTypedData(bytes: $0.content))
      },
      trace: trace.all.map {
        ExchangeMessage(
          command: FlutterStandardTypedData(bytes: $0.command),
          response: FlutterStandardTypedData(bytes: $0.response),
          microseconds: Int64($0.duration * 1_000_000))
      })
  }

  private static func demoCard() -> SimulatedCard {
    let holder = Data([0x5F, 0x20, 0x0B]) + Data("DEMO HOLDER".utf8)
    let expiry = Data([0x5F, 0x24, 0x03, 0x30, 0x12, 0x31])
    let first = Data([0x70, UInt8(holder.count + expiry.count)]) + holder + expiry
    let second = Data([0x70, 0x05, 0x9F, 0x36, 0x02, 0x00, 0x2A])
    return SimulatedCard(aid: demoAid, label: "CARDKIT DEMO", records: [1: [first], 2: [second]])
  }
}

/// Collects the exchanges a channel reports from its own executor.
private final class Trace: @unchecked Sendable {
  private let lock = NSLock()
  private var items: [APDUExchange] = []

  func add(_ item: APDUExchange) {
    lock.lock()
    items.append(item)
    lock.unlock()
  }

  var all: [APDUExchange] {
    lock.lock()
    defer { lock.unlock() }
    return items
  }
}
