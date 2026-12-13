import Foundation

/// The raw link to a card: send command bytes, receive response bytes with the status word.
public protocol CardTransport: Sendable {
    /// - Throws: ``CardKitError/transport(_:)`` if the link fails.
    func transceive(_ command: Data) async throws -> Data
}

/// One command and its answer as they crossed the link, for protocol traces.
///
/// A trace holds everything exchanged, including any PIN and any personal data. Show it in
/// debugging tools only.
public struct APDUExchange: Equatable, Sendable {
    public let command: Data
    public let response: Data
    /// How long the card took to answer, in seconds.
    public let duration: TimeInterval
}

/// Sends commands over a ``CardTransport`` and handles the two status words that ask the
/// terminal to act before the answer is complete: `61xx` (fetch the rest with GET RESPONSE)
/// and `6Cxx` (repeat with the exact length).
///
/// An actor, because a card processes one command at a time.
public actor CardChannel {
    private static let maxGetResponseRounds = 256

    private let transport: any CardTransport
    private let onExchange: (@Sendable (APDUExchange) -> Void)?

    /// - Parameter onExchange: called for every exchange, including the ones the channel adds.
    public init(transport: any CardTransport, onExchange: (@Sendable (APDUExchange) -> Void)? = nil) {
        self.transport = transport
        self.onExchange = onExchange
    }

    /// Sends a command and returns the complete response. The status word is returned as it
    /// is; use ``ResponseAPDU/requireSuccess()`` to insist on `9000`.
    public func transmit(_ command: CommandAPDU) async throws -> ResponseAPDU {
        var response = try await exchange(command)

        if let exact = response.statusWord.correctLength {
            response = try await exchange(command.with(ne: exact))
        }

        var collected = Data()
        var rounds = 0
        while let remaining = response.statusWord.remainingBytes {
            rounds += 1
            guard rounds <= Self.maxGetResponseRounds else {
                throw CardKitError.malformed(reason: "card keeps announcing more response data", offset: nil)
            }
            collected.append(response.data)
            // GET RESPONSE goes out in the interindustry class, on the logical channel (the
            // two low bits) of the command it completes.
            response = try await exchange(CommandAPDU(cla: command.cla & 0x03, ins: 0xC0, ne: remaining))
        }
        return ResponseAPDU(data: collected + response.data, statusWord: response.statusWord)
    }

    private func exchange(_ command: CommandAPDU) async throws -> ResponseAPDU {
        let bytes = command.encoded()
        let start = DispatchTime.now().uptimeNanoseconds
        let answer = try await transport.transceive(bytes)
        let elapsed = Double(DispatchTime.now().uptimeNanoseconds - start) / 1_000_000_000
        onExchange?(APDUExchange(command: bytes, response: answer, duration: elapsed))
        return try ResponseAPDU(answer)
    }
}
