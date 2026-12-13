import XCTest
@testable import CardKit

private func hex(_ text: String) -> Data {
    let digits = text.filter { !$0.isWhitespace }
    var data = Data()
    var index = digits.startIndex
    while index < digits.endIndex {
        let next = digits.index(index, offsetBy: 2)
        data.append(UInt8(digits[index..<next], radix: 16)!)
        index = next
    }
    return data
}

private extension Data {
    var hex: String { map { String(format: "%02X", $0) }.joined() }
}

/// A transport that expects an exact sequence of commands and plays back fixed answers.
private actor ScriptedTransport: CardTransport {
    private var script: [(command: String, answer: String)]
    private(set) var unexpected: [String] = []

    init(_ script: [(String, String)]) {
        self.script = script.map { (command: $0.0.filter { !$0.isWhitespace }, answer: $0.1) }
    }

    var isFinished: Bool { script.isEmpty && unexpected.isEmpty }

    func transceive(_ command: Data) async throws -> Data {
        guard !script.isEmpty, script[0].command == command.hex else {
            unexpected.append(command.hex)
            throw CardKitError.transport("unexpected command \(command.hex)")
        }
        return hex(script.removeFirst().answer)
    }
}

final class CommandAPDUTests: XCTestCase {
    func testEncodesEveryCase() {
        XCTAssertEqual(CommandAPDU(cla: 0x00, ins: 0xA4).encoded().hex, "00A40000")
        XCTAssertEqual(CommandAPDU(cla: 0x00, ins: 0xB2, p1: 0x01, p2: 0x0C, ne: 16).encoded().hex, "00B2010C10")
        XCTAssertEqual(CommandAPDU(cla: 0x00, ins: 0xB2, p1: 0x01, p2: 0x0C, ne: 256).encoded().hex, "00B2010C00")
        XCTAssertEqual(CommandAPDU(cla: 0x00, ins: 0x20, p2: 0x80, data: hex("AABBCCDD")).encoded().hex, "0020008004AABBCCDD")
        XCTAssertEqual(CommandAPDU.select(aid: hex("F00000000101")).encoded().hex, "00A4040006F0000000010100")
        XCTAssertEqual(CommandAPDU(cla: 0x00, ins: 0xB0, ne: 257).encoded().hex, "00B00000000101")
        XCTAssertEqual(CommandAPDU(cla: 0x00, ins: 0xB0, ne: 65536).encoded().hex, "00B00000000000")
    }

    func testExtendedCaseFourUsesTwoByteLengths() {
        let bytes = CommandAPDU(cla: 0x80, ins: 0x2A, p1: 0x9E, p2: 0x9A, data: Data(repeating: 0x22, count: 300), ne: 5).encoded()
        XCTAssertEqual(bytes.count, 4 + 3 + 300 + 2)
        XCTAssertEqual(bytes.prefix(7).hex, "802A9E9A00012C")
        XCTAssertEqual(bytes.suffix(2).hex, "0005")
    }

    func testReadRecordPacksTheFileIdentifierIntoP2() {
        XCTAssertEqual(CommandAPDU.readRecord(sfi: 1, record: 1).encoded().hex, "00B2010C00")
    }
}

final class ResponseAPDUTests: XCTestCase {
    func testSplitsDataFromStatusWord() throws {
        let response = try ResponseAPDU(hex("6F028400 9000"))
        XCTAssertEqual(response.data.hex, "6F028400")
        XCTAssertEqual(response.statusWord, .ok)
    }

    func testSplitsASliceThatDoesNotStartAtIndexZero() throws {
        let slice = hex("FFFF AABB 6A82").dropFirst(2)
        let response = try ResponseAPDU(slice)
        XCTAssertEqual(response.data.hex, "AABB")
        XCTAssertEqual(response.statusWord.description, "6A82")
    }

    func testFewerThanTwoBytesIsMalformed() {
        XCTAssertThrowsError(try ResponseAPDU(Data([0x90])))
    }

    func testRequireSuccessThrowsTheStatus() {
        XCTAssertThrowsError(try ResponseAPDU(hex("6A82")).requireSuccess()) { error in
            XCTAssertEqual(error as? CardKitError, .status(StatusWord(0x6A82)))
        }
    }

    func testLengthsInStatusWords() {
        XCTAssertEqual(StatusWord(0x611A).remainingBytes, 26)
        XCTAssertEqual(StatusWord(0x6100).remainingBytes, 256)
        XCTAssertEqual(StatusWord(0x6C0E).correctLength, 14)
        XCTAssertNil(StatusWord.ok.remainingBytes)
    }
}

final class TLVTests: XCTestCase {
    func testParsesANestedTemplateThroughRust() throws {
        let objects = try TLV.parse(hex("6F 0E 84 06 F00000000101 A5 04 50 02 4849 5A 01 11"))
        XCTAssertEqual(objects.map(\.tag), [0x6F, 0x5A])
        XCTAssertEqual(objects.find(0x84)?.value?.hex, "F00000000101")
        XCTAssertEqual(objects.find(0x50)?.value.map { String(decoding: $0, as: UTF8.self) }, "HI")
        XCTAssertNil(objects.find(0x9F26))
        guard case .constructed(_, let children) = objects[0] else { return XCTFail("6F should be constructed") }
        XCTAssertEqual(children.map(\.tag), [0x84, 0xA5])
    }

    func testReportsMalformedInputWithItsOffset() {
        XCTAssertThrowsError(try TLV.parse(hex("5A 01 11 30 80"))) { error in
            XCTAssertEqual(error as? CardKitError, .malformed(reason: "indefinite length is not allowed", offset: 4))
        }
    }

    func testHonoursTheDepthLimit() throws {
        XCTAssertThrowsError(try TLV.parse(hex("E0 02 E0 00"), maxDepth: 1))
        XCTAssertEqual(try TLV.parse(hex("E0 02 E0 00"), maxDepth: 2).count, 1)
    }

    func testParsesASliceThatDoesNotStartAtIndexZero() throws {
        XCTAssertEqual(try TLV.parse(hex("FF 5A 01 11").dropFirst()).first?.value?.hex, "11")
    }
}

final class CardChannelTests: XCTestCase {
    private let select = CommandAPDU.select(aid: hex("F00000000101"))

    func testPassesAPlainExchangeThrough() async throws {
        let transport = ScriptedTransport([("00A4040006F0000000010100", "6F00 9000")])
        let response = try await CardChannel(transport: transport).transmit(select)
        XCTAssertEqual(response.data.hex, "6F00")
        let finished = await transport.isFinished
        XCTAssertTrue(finished)
    }

    func testFetchesDataAnnouncedBy61xxInSeveralRounds() async throws {
        let transport = ScriptedTransport([
            ("00B2010C00", "AABB 6102"),
            ("00C0000002", "CCDD 6100"),
            ("00C0000000", "EE 9000"),
        ])
        let response = try await CardChannel(transport: transport).transmit(.readRecord(sfi: 1, record: 1))
        XCTAssertEqual(response.data.hex, "AABBCCDDEE")
        XCTAssertEqual(response.statusWord, .ok)
        let finished = await transport.isFinished
        XCTAssertTrue(finished)
    }

    func testRepeatsOnceWithTheLengthNamedBy6Cxx() async throws {
        let transport = ScriptedTransport([
            ("00B2010C00", "6C03"),
            ("00B2010C03", "6C04"),
        ])
        let response = try await CardChannel(transport: transport).transmit(.readRecord(sfi: 1, record: 1))
        XCTAssertEqual(response.statusWord, StatusWord(0x6C04))
        let finished = await transport.isFinished
        XCTAssertTrue(finished)
    }

    func testGivesUpOnACardThatAnnouncesMoreDataForever() async {
        struct Endless: CardTransport {
            func transceive(_ command: Data) async throws -> Data { Data([0xAA, 0x61, 0x01]) }
        }
        do {
            _ = try await CardChannel(transport: Endless()).transmit(select)
            XCTFail("expected an error")
        } catch {
            XCTAssertEqual(error as? CardKitError, .malformed(reason: "card keeps announcing more response data", offset: nil))
        }
    }

    func testReportsEveryExchange() async throws {
        final class Trace: @unchecked Sendable {
            private let lock = NSLock()
            private var items: [APDUExchange] = []
            func add(_ item: APDUExchange) { lock.lock(); items.append(item); lock.unlock() }
            var all: [APDUExchange] { lock.lock(); defer { lock.unlock() }; return items }
        }
        let trace = Trace()
        let transport = ScriptedTransport([
            ("00A4040006F0000000010100", "6104"),
            ("00C0000004", "6F028400 9000"),
        ])
        _ = try await CardChannel(transport: transport, onExchange: { trace.add($0) }).transmit(select)
        XCTAssertEqual(trace.all.map(\.command.hex), ["00A4040006F0000000010100", "00C0000004"])
        XCTAssertEqual(trace.all.last?.response.hex, "6F0284009000")
    }
}

final class CardScannerTests: XCTestCase {
    private let aid = hex("F00000000101")

    private func card() -> SimulatedCard {
        SimulatedCard(aid: aid, label: "DEMO", records: [
            1: [hex("70 03 5A 01 11"), hex("70 03 5A 01 22")],
            3: [hex("DEADBEEF")],
        ])
    }

    func testReadsTheAnswerToSelectAndEveryRecord() async throws {
        let scan = try await CardScanner.scan(CardChannel(transport: card()), aid: aid)

        XCTAssertEqual(scan.selectResponse.hex, "6F108406F00000000101A506500444454D4F")
        let label = try TLV.parse(scan.selectResponse).find(0x50)?.value
        XCTAssertEqual(label.map { String(decoding: $0, as: UTF8.self) }, "DEMO")
        XCTAssertEqual(scan.records.map { [$0.sfi, $0.number] }, [[1, 1], [1, 2], [3, 1]])
        XCTAssertEqual(scan.records[1].content.hex, "70035A0122")
    }

    func testHonoursTheLimits() async throws {
        let scan = try await CardScanner.scan(CardChannel(transport: card()), aid: aid, maxSfi: 1, maxRecordsPerFile: 1)
        XCTAssertEqual(scan.records.count, 1)
    }

    func testAnApplicationThatIsNotOnTheCardIsAStatusError() async {
        do {
            _ = try await CardScanner.scan(CardChannel(transport: card()), aid: hex("A000000001"))
            XCTFail("expected an error")
        } catch {
            XCTAssertEqual(error as? CardKitError, .status(StatusWord(0x6A82)))
        }
    }
}

final class SimulatedCardTests: XCTestCase {
    private let card = SimulatedCard(aid: hex("F00000000101"), label: "DEMO", records: [1: [hex("7000")]])

    private func send(_ command: String) async throws -> String {
        try await card.transceive(hex(command)).hex
    }

    func testNothingCanBeReadBeforeSelect() async throws {
        let answer = try await send("00B2010C00")
        XCTAssertEqual(answer, "6985")
    }

    func testSelectAcceptsAPrefixAndRejectsOtherNames() async throws {
        let unknown = try await send("00A4040005A00000000100")
        XCTAssertEqual(unknown, "6A82")
        let prefix = try await send("00A4040004F000000000")
        XCTAssertTrue(prefix.hasSuffix("9000"))
    }

    func testStatusWordsForMissingFilesRecordsAndBadCommands() async throws {
        _ = try await send("00A4040006F0000000010100")
        let cases = [
            "00B2010C00": "70009000",  // SFI 1, record 1
            "00B2020C00": "6A83",      // no record 2
            "00B2011400": "6A82",      // no SFI 2
            "00B2010400": "6A86",      // SFI 0 is "current file", not supported
            "00880000": "6D00",        // unknown instruction
            "80B2010C00": "6E00",      // unknown class
            "00A4": "6700",            // too short to be an APDU
            "00A4040006F000": "6700",  // Lc longer than the data
        ]
        for (command, expected) in cases {
            let answer = try await send(command)
            XCTAssertEqual(answer, expected, "command \(command)")
        }
    }
}
