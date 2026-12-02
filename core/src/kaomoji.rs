//! Kaomoji and classic emoticons for the kaomoji panel. The list is our own (MIT, like the rest of
//! the project); each category keeps the order the panel shows.

pub struct KaomojiCategory {
    pub id: &'static str,
    pub items: &'static [&'static str],
}

pub const KAOMOJI: &[KaomojiCategory] = &[
    KaomojiCategory {
        id: "classic",
        items: &[
            ":-)", ":)", ";-)", ":-D", "xD", ":-P", ":-(", ":'(", ":-O", ":-|", ":-/", ":-*", "<3",
            "</3", "B-)", "8-)", "O:-)", ">:-(", ":-S", "^_^", "-_-", "o_O", "T_T", "^^;",
        ],
    },
    KaomojiCategory {
        id: "happy",
        items: &[
            "(^▽^)", "(＾▽＾)", "(*^‿^*)", "(◕‿◕)", "(^_^)", "(≧▽≦)", "ヽ(・∀・)ﾉ", "(ﾉ◕ヮ◕)ﾉ*:・ﾟ✧",
            "(✿◠‿◠)", "＼(^o^)／", "(*≧ω≦*)", "(o^▽^o)", "(⌒‿⌒)", "(｡◕‿◕｡)", "٩(◕‿◕)۶", "(•‿•)",
        ],
    },
    KaomojiCategory {
        id: "love",
        items: &[
            "(♥ω♥)", "(´∀`)♡", "(≧◡≦) ♡", "(*♡∀♡)", "♡(｡- ω -)", "(っ˘з(˘⌣˘ ) ♡", "(´ε` )♡", "(◍•ᴗ•◍)❤",
            "(灬♥ω♥灬)", "♡＼(￣▽￣)／♡", "(ღ˘⌣˘ღ)", "( ˘ ³˘)♥",
        ],
    },
    KaomojiCategory {
        id: "hug",
        items: &[
            "(づ｡◕‿‿◕｡)づ", "(っ´▽`)っ", "⊂(・▽・⊂)", "(つ≧▽≦)つ", "(づ￣ ³￣)づ", "⊂(￣▽￣)⊃",
            "(ノ^_^)ノ", "(っ◕‿◕)っ",
        ],
    },
    KaomojiCategory {
        id: "sad",
        items: &[
            "(╥﹏╥)", "(T_T)", "(;_;)", "(ಥ﹏ಥ)", "(._.)", "(´；ω；`)", "(っ˘̩╭╮˘̩)っ", "(｡•́︿•̀｡)",
            "(ノ_<。)", "(-_-;)", "(´・ω・`)", "(︶︹︺)",
        ],
    },
    KaomojiCategory {
        id: "angry",
        items: &[
            "(╬ಠ益ಠ)", "(ノಠ益ಠ)ノ彡┻━┻", "(¬_¬)", "(ಠ_ಠ)", "ヽ(`Д´)ﾉ", "(#`Д´)", "(╯°□°)╯︵ ┻━┻",
            "(屮ﾟДﾟ)屮", "(｀へ´)", "(・`ω´・)",
        ],
    },
    KaomojiCategory {
        id: "surprise",
        items: &[
            "(°o°)", "(⊙_⊙)", "(O_O)", "Σ(°△°|||)", "(ﾟДﾟ;)", "w(°ｏ°)w", "(◎_◎;)", "(・□・;)",
            "(゜゜)", "Σ(ﾟロﾟ)",
        ],
    },
    KaomojiCategory {
        id: "playful",
        items: &[
            "(^_-)", "(¬‿¬)", "( ͡° ͜ʖ ͡°)", "(￢‿￢ )", "(≖‿≖)", "(•̀ᴗ•́)و", "(～￣▽￣)～", "┌(・。・)┘♪",
            "♪ヽ(^^ヽ)♪", "(☞ﾟヮﾟ)☞", "¯\\_(ツ)_/¯", "(⌐■_■)",
        ],
    },
    KaomojiCategory {
        id: "animals",
        items: &[
            "(=^･ω･^=)", "(=①ω①=)", "ʕ•ᴥ•ʔ", "ʕ ·ᴥ·ʔ", "(U・ᴥ・U)", "▼・ᴥ・▼", "(•ㅅ•)", "/ᐠ｡ꞈ｡ᐟ\\",
            "( ･ω･)", "(°)#))<<", "~>°)~~~", "<・ )))><<",
        ],
    },
    KaomojiCategory {
        id: "greeting",
        items: &[
            "(^o^)/", "(￣▽￣)ノ", "ヾ(・ω・)ノ", "(･ω･)ﾉ", "(*・ω・)ﾉ", "( ´ ▽ ` )ﾉ", "(^_^)/~~", "(._.)ノ",
            "m(_ _)m", "(シ_ _)シ",
        ],
    },
];

#[cfg(test)]
mod tests {
    use super::KAOMOJI;
    use std::collections::HashSet;

    #[test]
    fn categories_are_unique_non_empty_and_fit_one_cell() {
        let ids: HashSet<_> = KAOMOJI.iter().map(|c| c.id).collect();
        assert_eq!(ids.len(), KAOMOJI.len());
        let mut seen = HashSet::new();
        for category in KAOMOJI {
            assert!(category.items.len() >= 8, "{}", category.id);
            for item in category.items {
                assert!(seen.insert(*item), "duplicate {item}");
                assert!(!item.contains('\n') && !item.contains('\t'));
                assert!((2..=24).contains(&item.chars().count()), "{item}");
            }
        }
    }
}
