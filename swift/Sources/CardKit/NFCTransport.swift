#if canImport(CoreNFC) && os(iOS)
import CoreNFC
import Foundation

/// A ``CardTransport`` over an ISO 7816 tag that Core NFC has connected to.
///
/// Core NFC splits the status word off the response; this puts it back so the bytes look
/// the same as on every other transport.
public struct NFCISO7816Transport: CardTransport, @unchecked Sendable {
    // NFCISO7816Tag is not declared Sendable. The tag is only used through CardChannel, an
    // actor, so its commands never overlap.
    private let tag: any NFCISO7816Tag

    public init(tag: any NFCISO7816Tag) {
        self.tag = tag
    }

    public func transceive(_ command: Data) async throws -> Data {
        guard let apdu = NFCISO7816APDU(data: command) else {
            throw CardKitError.transport("Core NFC rejected the command APDU")
        }
        do {
            let (data, sw1, sw2) = try await tag.sendCommand(apdu: apdu)
            return data + [sw1, sw2]
        } catch {
            throw CardKitError.transport(error.localizedDescription)
        }
    }
}

/// Runs one NFC reader session: shows the system sheet, waits for an ISO 7816 card, connects
/// and hands a ``CardChannel`` to the caller's closure.
///
/// The app needs the "Near Field Communication Tag Reading" capability, an
/// `NFCReaderUsageDescription` and, in Info.plist under
/// `com.apple.developer.nfc.readersession.iso7816.select-identifiers`, every application
/// identifier it wants to select.
///
/// This type has been compiled but not run: Core NFC does not work in the simulator.
public final class NFCCardSession: NSObject, NFCTagReaderSessionDelegate, @unchecked Sendable {
    public typealias Work = @Sendable (CardChannel) async throws -> Void

    private let work: Work
    private let onExchange: (@Sendable (APDUExchange) -> Void)?
    private var continuation: CheckedContinuation<Void, Error>?
    private var session: NFCTagReaderSession?

    private init(onExchange: (@Sendable (APDUExchange) -> Void)?, work: @escaping Work) {
        self.work = work
        self.onExchange = onExchange
    }

    /// Returns when `work` has finished and the session has closed.
    /// - Throws: whatever `work` throws, or ``CardKitError/transport(_:)`` if no card could be
    ///   read, including when the user cancels.
    @MainActor
    public static func run(
        alertMessage: String,
        onExchange: (@Sendable (APDUExchange) -> Void)? = nil,
        work: @escaping Work
    ) async throws {
        guard NFCTagReaderSession.readingAvailable else {
            throw CardKitError.transport("NFC reading is not available on this device")
        }
        let runner = NFCCardSession(onExchange: onExchange, work: work)
        try await withCheckedThrowingContinuation { continuation in
            runner.continuation = continuation
            // Delegate callbacks arrive on the main queue, the same place `continuation`
            // and `session` are set, so access to them is serial.
            guard let session = NFCTagReaderSession(pollingOption: .iso14443, delegate: runner, queue: .main) else {
                runner.finish(.failure(CardKitError.transport("could not create an NFC session")))
                return
            }
            session.alertMessage = alertMessage
            runner.session = session
            session.begin()
        }
    }

    private func finish(_ result: Result<Void, Error>) {
        continuation?.resume(with: result)
        continuation = nil
        session = nil
    }

    public func tagReaderSessionDidBecomeActive(_ session: NFCTagReaderSession) {}

    public func tagReaderSession(_ session: NFCTagReaderSession, didInvalidateWithError error: Error) {
        // Also called after a deliberate invalidate(); by then the continuation is gone.
        finish(.failure(CardKitError.transport(error.localizedDescription)))
    }

    public func tagReaderSession(_ session: NFCTagReaderSession, didDetect tags: [NFCTag]) {
        guard let first = tags.first, case .iso7816(let tag) = first else {
            session.invalidate(errorMessage: "This card is not supported.")
            return
        }
        Task { @MainActor in
            do {
                try await session.connect(to: first)
                let channel = CardChannel(transport: NFCISO7816Transport(tag: tag), onExchange: onExchange)
                try await work(channel)
                finish(.success(()))
                session.invalidate()
            } catch {
                finish(.failure(error))
                session.invalidate(errorMessage: "The card could not be read.")
            }
        }
    }
}
#endif
