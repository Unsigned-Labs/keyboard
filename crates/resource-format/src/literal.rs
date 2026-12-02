//! The finite literal/marker subset of UTS #35 keyboard transforms.
//! No regex engine: unsupported syntax is an error, never a literal approximation.
use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub enum Atom {
    Text(char),
    Marker(String),
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct LiteralTransform {
    /// Standard CLDR syntax, not decoded text (escapes remain distinguishable).
    pub from: String,
    pub to: String,
}

/// Decode standard literal syntax. `pattern` rejects unescaped regex operators.
pub fn parse(value: &str, pattern: bool) -> Result<Vec<Atom>, String> {
    if value.len() > 16384 { return Err("literal rule exceeds 16 KiB".into()); }
    let mut chars = value.chars().peekable();
    let mut out = Vec::new();
    while let Some(c) = chars.next() {
        if c != '\\' {
            if pattern && ".^$*+?()[]{}|".contains(c) {
                return Err("supported form: literal Unicode/escaped characters and named markers only".into());
            }
            out.push(Atom::Text(c));
        } else {
            match chars.next() {
                Some(kind @ ('u' | 'm')) if chars.next() == Some('{') => {
                    let mut body = String::new();
                    loop {
                        match chars.next() {
                            Some('}') => break,
                            Some(c) => body.push(c),
                            None => return Err("unterminated CLDR escape".into()),
                        }
                    }
                    if kind == 'u' {
                        // CLDR permits a sequence of scalar values in a Unicode escape.
                        if body.is_empty() { return Err("empty Unicode escape".into()); }
                        for hex in body.split_whitespace() {
                            let c = u32::from_str_radix(hex, 16).ok().and_then(char::from_u32)
                                .ok_or("invalid Unicode scalar escape")?;
                            out.push(Atom::Text(c));
                        }
                    } else {
                        if body.is_empty() || body.len() > 64 || !body.chars().all(|c| c.is_ascii_alphanumeric() || c == '_') {
                            return Err("only named CLDR markers are supported".into());
                        }
                        out.push(Atom::Marker(body));
                    }
                }
                Some(c) if ".()?[]\\{}*/^+|$".contains(c) => out.push(Atom::Text(c)),
                _ => return Err("unsupported CLDR escape".into()),
            }
        }
        if out.len() > 128 { return Err("literal sequence exceeds 128 atoms".into()); }
    }
    Ok(out)
}

pub fn visible(atoms: &[Atom]) -> String {
    atoms.iter().filter_map(|a| match a { Atom::Text(c) => Some(*c), _ => None }).collect()
}

/// Projection outputs are already Unicode-decoded; only named markers retain CLDR syntax.
pub fn projection_atoms(output: &str) -> Result<Vec<Atom>, String> {
    let mut result = Vec::new();
    let mut rest = output;
    while let Some(i) = rest.find("\\m{") {
        result.extend(rest[..i].chars().map(Atom::Text));
        let end = rest[i..].find('}').ok_or("unterminated key marker")? + i + 1;
        result.extend(parse(&rest[i..end], false)?);
        rest = &rest[end..];
    }
    result.extend(rest.chars().map(Atom::Text));
    Ok(result)
}

pub fn encode(atoms: &[Atom]) -> String {
    atoms.iter().map(|a| match a {
        Atom::Text(c) => format!("\\u{{{:x}}}", *c as u32),
        Atom::Marker(id) => format!("\\m{{{id}}}"),
    }).collect()
}

impl LiteralTransform {
    pub fn validate(&self) -> Result<(), String> {
        if parse(&self.from, true)?.is_empty() { return Err("empty transform pattern".into()); }
        // '$' substitutions are deliberately not in this subset; an escaped dollar is literal.
        let mut escaped = false;
        for c in self.to.chars() {
            if c == '$' && !escaped { return Err("literal replacement must escape dollar signs".into()); }
            escaped = c == '\\' && !escaped;
        }
        parse(&self.to, false)?;
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn literal_escapes_are_distinct_from_markers() {
        assert_eq!(parse(r"\u{5c}m\u{7b}dead\u{7d}", true).unwrap(), r"\m{dead}".chars().map(Atom::Text).collect::<Vec<_>>());
        assert_eq!(parse(r"\m{dead}", true).unwrap(), vec![Atom::Marker("dead".into())]);
        assert_eq!(visible(&parse(r"\m{dead}\u{9cd}", false).unwrap()), "্");
    }

    #[test]
    fn unsupported_regex_and_bad_escapes_are_refused() {
        for pattern in [".", "[ab]", "(a)", "a?", "a|b", "^a", r"\m{.}", r"\m{dead", r"\u{d800}", r"\u{110000}", r"\1", r"\p{L}", r"\q"] {
            assert!(parse(pattern, true).is_err(), "{pattern}");
        }
        assert!(LiteralTransform { from: "".into(), to: "a".into() }.validate().is_err());
        assert!(LiteralTransform { from: "a".into(), to: "$1".into() }.validate().is_err());
        assert!(LiteralTransform { from: "a".into(), to: r"\$".into() }.validate().is_ok());
        assert!(parse(&"a".repeat(129), true).is_err());
    }

    #[test]
    fn named_marker_and_raw_rule_sizes_are_bounded() {
        assert!(parse(&format!("\\m{{{}}}", "a".repeat(65)), true).is_err());
        assert!(parse(&format!("\\u{{{}61}}", "0".repeat(16384)), true).is_err());
    }

    #[test]
    fn escaped_atom_sequences_round_trip_without_unicode_normalization() {
        let values = ['\0', '\\', '$', '.', ' ', 'ক', '্', 'ড়', '়', '‍', '‌', '🙂', '\u{10ffff}'];
        for a in values { for b in values {
            let atoms = vec![Atom::Text(a), Atom::Marker("test_1".into()), Atom::Text(b)];
            assert_eq!(parse(&encode(&atoms), true).unwrap(), atoms);
        }}
    }
}
