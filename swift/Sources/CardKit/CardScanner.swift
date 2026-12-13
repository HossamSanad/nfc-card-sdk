import Foundation

/// One record read from a card.
public struct CardRecord: Equatable, Sendable {
    /// Short file identifier of the file the record is in.
    public let sfi: UInt8
    /// Record number within that file.
    public let number: UInt8
    public let content: Data
}

/// What ``CardScanner`` found in one application.
public struct CardScan: Equatable, Sendable {
    public let aid: Data
    /// The card's answer to SELECT, normally the file control information template.
    public let selectResponse: Data
    /// Every record that could be read, ordered by file and record number.
    public let records: [CardRecord]
}

/// Reads everything an application lets anyone read: its answer to SELECT and the records of
/// its files.
///
/// A card does not list its files, so the scanner asks for record 1, 2, 3 and so on of each
/// short file identifier and moves to the next file at the first refusal.
public enum CardScanner {
    /// - Parameters:
    ///   - maxSfi: highest short file identifier to try, 1 to 30.
    ///   - maxRecordsPerFile: most records to read from one file, 1 to 254.
    /// - Throws: ``CardKitError/status(_:)`` if the application cannot be selected.
    public static func scan(
        _ channel: CardChannel,
        aid: Data,
        maxSfi: UInt8 = 10,
        maxRecordsPerFile: UInt8 = 16
    ) async throws -> CardScan {
        precondition((1...30).contains(maxSfi), "maxSfi out of range")
        precondition((1...254).contains(maxRecordsPerFile), "maxRecordsPerFile out of range")

        let selected = try await channel.transmit(.select(aid: aid)).requireSuccess()
        var records: [CardRecord] = []
        for sfi in 1...maxSfi {
            for number in 1...maxRecordsPerFile {
                let response = try await channel.transmit(.readRecord(sfi: sfi, record: number))
                // Any refusal ends this file: no such file, no such record, or not allowed.
                guard response.statusWord.isSuccess else { break }
                records.append(CardRecord(sfi: sfi, number: number, content: response.data))
            }
        }
        return CardScan(aid: aid, selectResponse: selected.data, records: records)
    }
}
