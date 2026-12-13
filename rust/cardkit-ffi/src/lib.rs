//! The foreign-function boundary of `cardkit-tlv`.
//!
//! UniFFI generates the Kotlin and Swift code that calls into this crate. The interface is one
//! function taking bytes and returning a flat list, so a whole parse costs a single crossing
//! and no handles to Rust objects ever live on the other side.

// `unsafe` cannot be forbidden here as it is in `cardkit-tlv`: the scaffolding UniFFI
// generates needs it to implement the C ABI. The code written in this file uses none.

uniffi::setup_scaffolding!();

/// One data object in document order. See `cardkit_tlv::Entry`.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct TlvEntry {
    /// The tag bytes read as one big-endian number.
    pub tag: u32,
    /// How many constructed objects enclose this one.
    pub depth: u8,
    /// Whether the entries that follow with a greater depth are this object's children.
    pub constructed: bool,
    /// The value of a primitive object. Empty for a constructed one: its children carry
    /// the content, and sending it twice would double the bytes copied across the boundary.
    pub value: Vec<u8>,
}

/// The input is not valid BER-TLV.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Error)]
pub enum TlvParseError {
    /// The only kind of failure: the bytes break an encoding rule.
    Malformed {
        /// What is wrong, in English.
        reason: String,
        /// Offset of the offending byte in the input.
        offset: u32,
    },
}

impl std::fmt::Display for TlvParseError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        let Self::Malformed { reason, offset } = self;
        write!(f, "{reason} (at offset {offset})")
    }
}

impl std::error::Error for TlvParseError {}

/// Decodes a sequence of BER-TLV data objects that fills `input` completely.
#[uniffi::export]
pub fn parse_tlv(input: Vec<u8>, max_depth: u8) -> Result<Vec<TlvEntry>, TlvParseError> {
    let entries = cardkit_tlv::parse(&input, max_depth).map_err(|error| {
        let text = error.to_string();
        // Display appends " (at offset N)"; the offset travels in its own field.
        let reason = text
            .rsplit_once(" (at offset")
            .map_or(text.as_str(), |(reason, _)| reason);
        TlvParseError::Malformed {
            reason: reason.to_owned(),
            // The input arrived as one buffer over the C ABI, so offsets fit u32 in practice;
            // saturate rather than wrap if they ever do not.
            offset: u32::try_from(error.offset).unwrap_or(u32::MAX),
        }
    })?;
    Ok(entries
        .into_iter()
        .map(|entry| TlvEntry {
            tag: entry.tag,
            depth: entry.depth,
            constructed: entry.constructed,
            value: if entry.constructed {
                Vec::new()
            } else {
                entry.value.to_vec()
            },
        })
        .collect())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn flattens_a_template_without_repeating_its_content() {
        let entries = parse_tlv(vec![0x6F, 0x03, 0x84, 0x01, 0xAA], 8).unwrap();
        assert_eq!(
            entries,
            [
                TlvEntry {
                    tag: 0x6F,
                    depth: 0,
                    constructed: true,
                    value: vec![]
                },
                TlvEntry {
                    tag: 0x84,
                    depth: 1,
                    constructed: false,
                    value: vec![0xAA]
                },
            ]
        );
    }

    #[test]
    fn reports_reason_and_offset_separately() {
        let error = parse_tlv(vec![0x5A, 0x05, 0x01], 8).unwrap_err();
        assert_eq!(
            error,
            TlvParseError::Malformed {
                reason: "value runs past the end".into(),
                offset: 1
            }
        );
        assert_eq!(error.to_string(), "value runs past the end (at offset 1)");
    }
}
