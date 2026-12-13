import Foundation

/// A card that exists only in memory, for demos and tests without a reader.
///
/// It is deliberately smaller than the Kotlin SDK's simulated card: one application, SELECT
/// by name and READ RECORD, data and status word returned together.
public final class SimulatedCard: CardTransport, @unchecked Sendable {
    private let aid: Data
    private let label: String
    private let records: [UInt8: [Data]]

    private let lock = NSLock()
    private var selected = false

    /// - Parameters:
    ///   - aid: application identifier, 5 to 16 bytes.
    ///   - label: ASCII name returned in the answer to SELECT, at most 16 characters.
    ///   - records: the records of each file, keyed by short file identifier (1 to 30).
    ///     Record numbers start at 1; each record has at most 254 bytes.
    public init(aid: Data, label: String, records: [UInt8: [Data]]) {
        precondition((5...16).contains(aid.count), "an AID has 5 to 16 bytes")
        precondition(label.utf8.count <= 16 && label.allSatisfy(\.isASCII), "the label must be short ASCII")
        precondition(records.keys.allSatisfy { (1...30).contains($0) }, "SFI out of range")
        precondition(records.values.allSatisfy { $0.count <= 254 && $0.allSatisfy { $0.count <= 254 } }, "record too long")
        self.aid = aid
        self.label = label
        self.records = records
    }

    public func transceive(_ command: Data) async throws -> Data {
        let bytes = [UInt8](command)
        guard bytes.count >= 4 else { return Data([0x67, 0x00]) }
        let (cla, ins, p1, p2) = (bytes[0], bytes[1], bytes[2], bytes[3])
        guard cla == 0x00 else { return Data([0x6E, 0x00]) }

        switch ins {
        case 0xA4:
            guard p1 == 0x04, p2 == 0x00 else { return Data([0x6A, 0x86]) }
            guard bytes.count >= 6 else { return Data([0x67, 0x00]) }
            let length = Int(bytes[4])
            guard length > 0, bytes.count >= 5 + length else { return Data([0x67, 0x00]) }
            // A name may be given as a prefix of the identifier.
            let name = bytes[5..<(5 + length)]
            guard aid.starts(with: name) else { return Data([0x6A, 0x82]) }
            setSelected(true)
            return fileControlInformation() + [0x90, 0x00]

        case 0xB2:
            guard isSelected() else { return Data([0x69, 0x85]) }
            let sfi = p2 >> 3
            guard p2 & 0x07 == 0x04, sfi != 0 else { return Data([0x6A, 0x86]) }
            guard let file = records[sfi] else { return Data([0x6A, 0x82]) }
            guard p1 >= 1, Int(p1) <= file.count else { return Data([0x6A, 0x83]) }
            return file[Int(p1) - 1] + [0x90, 0x00]

        default:
            return Data([0x6D, 0x00])
        }
    }

    private func isSelected() -> Bool {
        lock.lock()
        defer { lock.unlock() }
        return selected
    }

    private func setSelected(_ value: Bool) {
        lock.lock()
        selected = value
        lock.unlock()
    }

    /// `6F { 84 <AID>, A5 { 50 <label> } }`. Every length is below 128, so one length byte each.
    private func fileControlInformation() -> Data {
        let labelBytes = Data(label.utf8)
        let proprietary = Data([0x50, UInt8(labelBytes.count)]) + labelBytes
        let content = Data([0x84, UInt8(aid.count)]) + aid + Data([0xA5, UInt8(proprietary.count)]) + proprietary
        return Data([0x6F, UInt8(content.count)]) + content
    }
}
