import CardKitFFI
import Foundation

/// A BER-TLV data object.
///
/// Decoding is done by the Rust crate `cardkit-tlv`, the same code the Kotlin SDK can use, so
/// both platforms accept and reject exactly the same card data.
public indirect enum TLV: Equatable, Sendable {
    /// A data object whose value is plain bytes.
    case primitive(tag: UInt32, value: Data)
    /// A data object whose value is a sequence of further data objects.
    case constructed(tag: UInt32, children: [TLV])

    /// The tag bytes read as one big-endian number, for example `0x9F26`.
    public var tag: UInt32 {
        switch self {
        case .primitive(let tag, _), .constructed(let tag, _): return tag
        }
    }

    /// The value of a primitive object; `nil` for a constructed one.
    public var value: Data? {
        if case .primitive(_, let value) = self { return value }
        return nil
    }

    /// The first object with the given tag, looking at this object and then depth-first
    /// through everything nested in it.
    public func find(_ tag: UInt32) -> TLV? {
        if self.tag == tag { return self }
        if case .constructed(_, let children) = self {
            return children.find(tag)
        }
        return nil
    }

    /// Decodes a sequence of data objects that fills `data` completely.
    ///
    /// - Parameter maxDepth: how many constructed objects may be nested inside each other.
    /// - Throws: ``CardKitError/malformed(reason:offset:)`` if the bytes are not valid BER-TLV.
    public static func parse(_ data: Data, maxDepth: UInt8 = 8) throws -> [TLV] {
        let entries: [TlvEntry]
        do {
            entries = try parseTlv(input: data, maxDepth: maxDepth)
        } catch let TlvParseError.Malformed(reason, offset) {
            throw CardKitError.malformed(reason: reason, offset: Int(offset))
        }
        var index = 0
        return buildLevel(entries, &index, depth: 0)
    }

    /// Rebuilds the tree from the flat, document-order list: an entry's children are the
    /// entries that follow it with a greater depth. Recursion is bounded by `maxDepth`.
    private static func buildLevel(_ entries: [TlvEntry], _ index: inout Int, depth: UInt8) -> [TLV] {
        var result: [TLV] = []
        while index < entries.count, entries[index].depth == depth {
            let entry = entries[index]
            index += 1
            if entry.constructed {
                result.append(.constructed(tag: entry.tag, children: buildLevel(entries, &index, depth: depth + 1)))
            } else {
                result.append(.primitive(tag: entry.tag, value: entry.value))
            }
        }
        return result
    }
}

extension Array where Element == TLV {
    /// The first object with the given tag anywhere in the list, searching depth-first.
    public func find(_ tag: UInt32) -> TLV? {
        for item in self {
            if let found = item.find(tag) { return found }
        }
        return nil
    }
}
