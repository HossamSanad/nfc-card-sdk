import Foundation

/// Errors thrown by CardKit.
public enum CardKitError: Error, Equatable, Sendable {
    /// Bytes received from a card do not follow the expected encoding. Card data is untrusted
    /// input, so every decoder reports violations this way.
    case malformed(reason: String, offset: Int?)
    /// The card answered with a status word other than `9000` where success was required.
    case status(StatusWord)
    /// The link to the card failed.
    case transport(String)
}

/// A command APDU as defined by ISO/IEC 7816-4.
///
/// The value holds the logical fields; ``encoded()`` chooses the short wire format when it
/// fits and the extended one when the data is longer than 255 bytes or more than 256 response
/// bytes are expected.
public struct CommandAPDU: Equatable, Sendable {
    public let cla: UInt8
    public let ins: UInt8
    public let p1: UInt8
    public let p2: UInt8
    /// Command data, at most 65535 bytes.
    public let data: Data
    /// Maximum number of response bytes expected, 1 to 65536, or `nil` for none. 256 is
    /// written as `Le = 00` in the short form and 65536 as `Le = 0000` in the extended form.
    public let ne: Int?

    /// - Precondition: `data.count <= 65535` and `ne` is `nil` or in `1...65536`. Violations
    ///   are programming errors, not card behaviour, so they trap.
    public init(cla: UInt8, ins: UInt8, p1: UInt8 = 0, p2: UInt8 = 0, data: Data = Data(), ne: Int? = nil) {
        precondition(data.count <= 65535, "command data too long")
        precondition(ne.map { (1...65536).contains($0) } ?? true, "Ne out of range")
        self.cla = cla
        self.ins = ins
        self.p1 = p1
        self.p2 = p2
        self.data = data
        self.ne = ne
    }

    /// Whether ``encoded()`` uses extended length fields.
    public var isExtended: Bool { data.count > 255 || (ne ?? 0) > 256 }

    /// The same command with a different expected response length.
    public func with(ne: Int?) -> CommandAPDU {
        CommandAPDU(cla: cla, ins: ins, p1: p1, p2: p2, data: data, ne: ne)
    }

    /// Encodes the command for transmission.
    public func encoded() -> Data {
        var out = Data([cla, ins, p1, p2])
        if isExtended {
            out.append(0x00)
            if !data.isEmpty {
                out.append(UInt8(data.count >> 8))
                out.append(UInt8(data.count & 0xFF))
                out.append(data)
            }
            if let ne {
                // 65536 wraps to 0000, which is how it is encoded.
                out.append(UInt8((ne >> 8) & 0xFF))
                out.append(UInt8(ne & 0xFF))
            }
        } else {
            if !data.isEmpty {
                out.append(UInt8(data.count))
                out.append(data)
            }
            if let ne {
                // 256 wraps to 00.
                out.append(UInt8(ne & 0xFF))
            }
        }
        return out
    }

    /// SELECT by application identifier.
    public static func select(aid: Data) -> CommandAPDU {
        CommandAPDU(cla: 0x00, ins: 0xA4, p1: 0x04, p2: 0x00, data: aid, ne: 256)
    }

    /// READ RECORD from the file with the given short file identifier (1 to 30).
    public static func readRecord(sfi: UInt8, record: UInt8) -> CommandAPDU {
        precondition((1...30).contains(sfi), "SFI out of range")
        return CommandAPDU(cla: 0x00, ins: 0xB2, p1: record, p2: (sfi << 3) | 0x04, ne: 256)
    }
}

/// The two status bytes that end every response APDU.
public struct StatusWord: Equatable, Sendable, CustomStringConvertible {
    public let value: UInt16

    public init(_ value: UInt16) { self.value = value }

    public static let ok = StatusWord(0x9000)

    public var sw1: UInt8 { UInt8(value >> 8) }
    public var sw2: UInt8 { UInt8(value & 0xFF) }
    public var isSuccess: Bool { value == 0x9000 }

    /// For `61xx`, the number of response bytes waiting for GET RESPONSE; `6100` means 256.
    public var remainingBytes: Int? { sw1 == 0x61 ? (sw2 == 0 ? 256 : Int(sw2)) : nil }

    /// For `6Cxx`, the exact Le the card wants the command repeated with; `6C00` means 256.
    public var correctLength: Int? { sw1 == 0x6C ? (sw2 == 0 ? 256 : Int(sw2)) : nil }

    public var description: String { String(format: "%04X", value) }
}

/// A response APDU: response data followed by a status word.
public struct ResponseAPDU: Equatable, Sendable {
    public let data: Data
    public let statusWord: StatusWord

    public init(data: Data, statusWord: StatusWord) {
        self.data = data
        self.statusWord = statusWord
    }

    /// Splits a response as received from the card.
    /// - Throws: ``CardKitError/malformed(reason:offset:)`` if there are fewer than two bytes.
    public init(_ bytes: Data) throws {
        guard bytes.count >= 2 else {
            throw CardKitError.malformed(reason: "a response APDU has at least 2 bytes, got \(bytes.count)", offset: nil)
        }
        // Data slices keep the indices of their parent, so index from startIndex.
        let split = bytes.endIndex - 2
        data = Data(bytes[bytes.startIndex..<split])
        statusWord = StatusWord(UInt16(bytes[split]) << 8 | UInt16(bytes[split + 1]))
    }

    /// Returns this response if the card reported success.
    /// - Throws: ``CardKitError/status(_:)`` otherwise.
    @discardableResult
    public func requireSuccess() throws -> ResponseAPDU {
        guard statusWord.isSuccess else { throw CardKitError.status(statusWord) }
        return self
    }
}
