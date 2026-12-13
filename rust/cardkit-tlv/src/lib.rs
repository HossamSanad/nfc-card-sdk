//! A decoder for BER-TLV data objects as smart cards send them (ISO/IEC 7816-4, EMV).
//!
//! The input comes from a card, so it is untrusted. The decoder borrows from the input and
//! never copies, never indexes without a bounds check and never recurses: nesting is tracked
//! on an explicit stack whose size is limited by the caller. It has no dependencies and
//! contains no `unsafe`.
//!
//! The result is a flat list in document order. Each [`Entry`] carries its nesting depth, so
//! the tree can be rebuilt by whoever needs one, and the list crosses a language boundary in
//! one piece.
//!
//! ```
//! let input = [0x6F, 0x05, 0x84, 0x01, 0xAA, 0x5A, 0x00];
//! let entries = cardkit_tlv::parse(&input, 8).unwrap();
//! assert_eq!(entries.len(), 3);
//! assert_eq!((entries[0].tag, entries[0].depth, entries[0].constructed), (0x6F, 0, true));
//! assert_eq!((entries[1].tag, entries[1].depth, entries[1].value), (0x84, 1, &[0xAA][..]));
//! ```

#![forbid(unsafe_code)]

use std::fmt;

/// Longest tag the decoder accepts, in bytes.
pub const MAX_TAG_BYTES: usize = 3;

/// One data object in document order.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Entry<'a> {
    /// The tag bytes read as one big-endian number, for example `0x9F26`.
    pub tag: u32,
    /// How many constructed objects enclose this one.
    pub depth: u8,
    /// Whether the value is itself a sequence of data objects. Those follow in the list with
    /// a greater depth.
    pub constructed: bool,
    /// The value field. For a constructed object this is the encoding of its children.
    pub value: &'a [u8],
}

/// Why the input is not valid BER-TLV.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ErrorKind {
    /// The input ends inside a multi-byte tag.
    TagTruncated,
    /// A tag has more than [`MAX_TAG_BYTES`] bytes.
    TagTooLong,
    /// The first byte after the leading tag byte carries no part of the tag number.
    TagMalformed,
    /// The input ends where a length field should start.
    LengthMissing,
    /// The indefinite length form (`80`), which ISO/IEC 7816-4 does not allow.
    IndefiniteLength,
    /// A length field of more than four bytes.
    LengthTooLong,
    /// The input ends inside a length field.
    LengthTruncated,
    /// The length is greater than the number of bytes left in the enclosing object.
    ValueOverrun,
    /// Constructed objects are nested deeper than the caller allows.
    TooDeep,
}

/// A decoding failure and the position of the byte that caused it.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Error {
    /// What went wrong.
    pub kind: ErrorKind,
    /// Offset into the input.
    pub offset: usize,
}

impl fmt::Display for Error {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        let reason = match self.kind {
            ErrorKind::TagTruncated => "tag cut off",
            ErrorKind::TagTooLong => "tag longer than 3 bytes",
            ErrorKind::TagMalformed => "malformed tag",
            ErrorKind::LengthMissing => "length field missing",
            ErrorKind::IndefiniteLength => "indefinite length is not allowed",
            ErrorKind::LengthTooLong => "length field too long",
            ErrorKind::LengthTruncated => "length field cut off",
            ErrorKind::ValueOverrun => "value runs past the end",
            ErrorKind::TooDeep => "nested too deep",
        };
        write!(f, "{reason} (at offset {})", self.offset)
    }
}

impl std::error::Error for Error {}

fn fail<T>(kind: ErrorKind, offset: usize) -> Result<T, Error> {
    Err(Error { kind, offset })
}

/// Decodes a sequence of data objects that fills `input` completely.
///
/// `00` bytes before, between and after objects are skipped, as ISO/IEC 7816-4 allows.
/// `max_depth` is the number of constructed objects that may be nested inside each other;
/// with 0, any constructed object is an error.
pub fn parse(input: &[u8], max_depth: u8) -> Result<Vec<Entry<'_>>, Error> {
    let mut entries = Vec::new();
    // The end offset of every constructed object that is currently open. Its length is the
    // depth of the object being read.
    let mut open_ends: Vec<usize> = Vec::new();
    let mut position = 0;

    loop {
        // Close every object that ends here.
        while open_ends.last() == Some(&position) {
            open_ends.pop();
        }
        let end = open_ends.last().copied().unwrap_or(input.len());
        if position >= end {
            // Only reachable at the top level: nested ends were closed above.
            break;
        }
        if input[position] == 0x00 {
            position += 1;
            continue;
        }

        let tag_start = position;
        let (tag, tag_size) = read_tag(input, position, end)?;
        position += tag_size;

        let length_start = position;
        let Some(&first) = input[..end].get(position) else {
            return fail(ErrorKind::LengthMissing, position);
        };
        position += 1;
        let length = if first < 0x80 {
            usize::from(first)
        } else {
            let count = usize::from(first & 0x7F);
            if count == 0 {
                return fail(ErrorKind::IndefiniteLength, length_start);
            }
            if count > 4 {
                return fail(ErrorKind::LengthTooLong, length_start);
            }
            if count > end - position {
                return fail(ErrorKind::LengthTruncated, length_start);
            }
            // At most four bytes, so the value fits u64 on every target.
            let mut wide: u64 = 0;
            for &byte in &input[position..position + count] {
                wide = (wide << 8) | u64::from(byte);
            }
            position += count;
            match usize::try_from(wide) {
                Ok(length) => length,
                Err(_) => return fail(ErrorKind::ValueOverrun, length_start),
            }
        };
        if length > end - position {
            return fail(ErrorKind::ValueOverrun, length_start);
        }

        let constructed = tag_first_byte(tag, tag_size) & 0x20 != 0;
        let depth = open_ends.len();
        let value = &input[position..position + length];
        if constructed {
            if depth >= usize::from(max_depth) {
                return fail(ErrorKind::TooDeep, tag_start);
            }
            // `depth < max_depth <= 255`, so the cast below cannot truncate.
            entries.push(Entry {
                tag,
                depth: depth as u8,
                constructed,
                value,
            });
            open_ends.push(position + length);
            // Continue inside the value.
        } else {
            entries.push(Entry {
                tag,
                depth: depth as u8,
                constructed,
                value,
            });
            position += length;
        }
    }
    Ok(entries)
}

fn tag_first_byte(tag: u32, size: usize) -> u8 {
    (tag >> (8 * (size - 1))) as u8
}

/// Reads a tag starting at `start` inside an object that ends at `end`. `start < end`.
fn read_tag(input: &[u8], start: usize, end: usize) -> Result<(u32, usize), Error> {
    let mut tag = u32::from(input[start]);
    let mut size = 1;
    if tag & 0x1F == 0x1F {
        loop {
            if start + size >= end {
                return fail(ErrorKind::TagTruncated, start);
            }
            if size == MAX_TAG_BYTES {
                return fail(ErrorKind::TagTooLong, start);
            }
            let next = input[start + size];
            if size == 1 && next & 0x7F == 0 {
                return fail(ErrorKind::TagMalformed, start);
            }
            tag = (tag << 8) | u32::from(next);
            size += 1;
            if next & 0x80 == 0 {
                break;
            }
        }
    }
    Ok((tag, size))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn hex(text: &str) -> Vec<u8> {
        let digits: Vec<u8> = text.bytes().filter(|b| !b.is_ascii_whitespace()).collect();
        digits
            .chunks(2)
            .map(|pair| u8::from_str_radix(std::str::from_utf8(pair).unwrap(), 16).unwrap())
            .collect()
    }

    fn shape(input: &[u8]) -> Vec<(u32, u8, usize)> {
        parse(input, 8)
            .unwrap()
            .iter()
            .map(|e| (e.tag, e.depth, e.value.len()))
            .collect()
    }

    fn error(text: &str) -> Error {
        parse(&hex(text), 8).unwrap_err()
    }

    #[test]
    fn parses_a_nested_template() {
        let input = hex("6F 0E 84 06 F00000000101 A5 04 50 02 4849");
        assert_eq!(
            shape(&input),
            [(0x6F, 0, 14), (0x84, 1, 6), (0xA5, 1, 4), (0x50, 2, 2)]
        );
        let entries = parse(&input, 8).unwrap();
        assert!(entries[0].constructed && !entries[1].constructed);
        assert_eq!(entries[3].value, b"HI");
    }

    #[test]
    fn returns_to_the_outer_level_after_a_template() {
        let input = hex("6F 03 84 01 AA 5A 01 11 70 00 5A 00");
        assert_eq!(
            shape(&input),
            [
                (0x6F, 0, 3),
                (0x84, 1, 1),
                (0x5A, 0, 1),
                (0x70, 0, 0),
                (0x5A, 0, 0)
            ]
        );
    }

    #[test]
    fn closes_several_templates_that_end_together() {
        let input = hex("E1 06 E2 04 E3 02 5A 00 5A 00");
        assert_eq!(
            shape(&input),
            [
                (0xE1, 0, 6),
                (0xE2, 1, 4),
                (0xE3, 2, 2),
                (0x5A, 3, 0),
                (0x5A, 0, 0)
            ]
        );
    }

    #[test]
    fn parses_multi_byte_tags() {
        assert_eq!(
            shape(&hex("BF0C 05 9F4D 02 0B0A")),
            [(0xBF0C, 0, 5), (0x9F4D, 1, 2)]
        );
        assert_eq!(shape(&hex("DF8101 01 FF")), [(0xDF8101, 0, 1)]);
    }

    #[test]
    fn parses_long_form_lengths() {
        let mut input = hex("53 81 C8");
        input.extend([0x5A; 200]);
        assert_eq!(shape(&input), [(0x53, 0, 200)]);

        let mut input = hex("53 82 01 2C");
        input.extend([0x5A; 300]);
        assert_eq!(shape(&input), [(0x53, 0, 300)]);

        assert_eq!(shape(&hex("5A 81 02 1234")), [(0x5A, 0, 2)]);
    }

    #[test]
    fn skips_filler_bytes() {
        assert_eq!(
            shape(&hex("00 00 5A 01 11 00 9F36 01 22 00 00")),
            [(0x5A, 0, 1), (0x9F36, 0, 1)]
        );
        assert_eq!(
            shape(&hex("6F 04 00 5A 00 00")),
            [(0x6F, 0, 4), (0x5A, 1, 0)]
        );
        assert!(shape(&[]).is_empty());
        assert!(shape(&[0, 0]).is_empty());
    }

    #[test]
    fn rejects_malformed_input_with_the_offending_offset() {
        use ErrorKind::*;
        let cases = [
            ("5A", LengthMissing, 1),
            ("9F", TagTruncated, 0),
            ("9F818101 00", TagTooLong, 0),
            ("9F8001 00", TagMalformed, 0),
            ("9F00 00", TagMalformed, 0),
            ("5A 01 11 30 80", IndefiniteLength, 4),
            ("5A 85 0000000001 00", LengthTooLong, 1),
            ("5A 82 01", LengthTruncated, 1),
            ("5A 05 0102", ValueOverrun, 1),
            ("5A 81 05 0102", ValueOverrun, 1),
            ("5A 84 FFFFFFFF 00", ValueOverrun, 1),
            ("6F 03 84 05 0102030405", ValueOverrun, 3),
            ("6F 02 84 01 FF", ValueOverrun, 3),
            ("6F 01 9F", TagTruncated, 2),
        ];
        for (text, kind, offset) in cases {
            assert_eq!(error(text), Error { kind, offset }, "input {text}");
        }
    }

    #[test]
    fn limits_nesting_depth() {
        fn nested(levels: usize) -> Vec<u8> {
            let mut bytes = Vec::new();
            for _ in 0..levels {
                let mut outer = vec![0xE0, bytes.len() as u8];
                outer.extend(&bytes);
                bytes = outer;
            }
            bytes
        }
        assert_eq!(parse(&nested(8), 8).unwrap().len(), 8);
        assert_eq!(parse(&nested(9), 8).unwrap_err().kind, ErrorKind::TooDeep);
        assert_eq!(
            parse(&hex("E0 00"), 0).unwrap_err(),
            Error {
                kind: ErrorKind::TooDeep,
                offset: 0
            }
        );
        assert_eq!(parse(&hex("5A 00"), 0).unwrap().len(), 1);
    }

    #[test]
    fn every_value_lies_inside_the_input() {
        // A small xorshift generator keeps the crate free of dependencies.
        let mut state: u64 = 0x7816_7816_7816_7816;
        let mut next = move || {
            state ^= state << 13;
            state ^= state >> 7;
            state ^= state << 17;
            state
        };
        for _ in 0..200_000 {
            let length = (next() % 24) as usize;
            let input: Vec<u8> = (0..length).map(|_| next() as u8).collect();
            if let Ok(entries) = parse(&input, 8) {
                let range = input.as_ptr_range();
                for entry in entries {
                    let value = entry.value.as_ptr_range();
                    assert!(range.start <= value.start && value.end <= range.end);
                    assert!(entry.depth < 8 || !entry.constructed);
                }
            }
        }
    }

    #[test]
    fn error_messages_name_the_offset() {
        assert_eq!(
            error("5A 05 0102").to_string(),
            "value runs past the end (at offset 1)"
        );
    }
}
