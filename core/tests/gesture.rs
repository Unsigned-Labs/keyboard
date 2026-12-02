use transliterator::{
    gesture::{GestureKey, GestureRequest, StrokePoint},
    PackStore,
};

fn store() -> PackStore {
    let mut s = PackStore::new();
    for id in [
        "in.unsigned.layout.qwerty",
        "in.unsigned.dictionary.en",
        "in.unsigned.input.en",
        "in.unsigned.dictionary.as",
        "in.unsigned.dictionary.bn",
        "in.unsigned.dictionary.hi",
        "in.unsigned.transliteration.as",
        "in.unsigned.transliteration.bn",
        "in.unsigned.transliteration.hi",
        "in.unsigned.input.as.phonetic",
        "in.unsigned.input.bn.phonetic",
        "in.unsigned.input.hi.phonetic",
    ] {
        let dir = transliterator::format::sources::default_packs()
            .unwrap_or_else(|e| panic!("{e}"))
            .join(id);
        let manifest: transliterator::format::Manifest =
            serde_json::from_slice(&std::fs::read(dir.join("pack.json")).unwrap()).unwrap();
        let mut files = vec![(
            "pack.json".into(),
            std::fs::read(dir.join("pack.json")).unwrap(),
        )];
        for f in manifest.files {
            files.push((f.path.clone(), std::fs::read(dir.join(f.path)).unwrap()));
        }
        s.load(&transliterator::format::container::write_zip(&files).unwrap())
            .unwrap();
    }
    s
}
fn request() -> GestureRequest {
    let mut keys = vec![];
    for (row, text, offset) in [
        (0, "qwertyuiop", 0.0),
        (1, "asdfghjkl", 0.25),
        (2, "zxcvbnm", 0.75),
    ] {
        for (i, c) in text.chars().enumerate() {
            keys.push(GestureKey {
                text: c.to_string(),
                x: (i as f64 + offset) * 40.0,
                y: row as f64 * 50.0,
                width: 40.0,
                height: 50.0,
            });
        }
    }
    // Independently hand-plotted h -> e -> l -> o. Repeated l needs no extra motion.
    let points = [
        (210., 75.),
        (160., 50.),
        (100., 25.),
        (180., 50.),
        (270., 75.),
        (340., 75.),
        (340., 25.),
    ]
    .into_iter()
    .enumerate()
    .map(|(i, (x, y))| StrokePoint {
        x,
        y,
        time_ms: i as u64 * 60,
    })
    .collect();
    GestureRequest {
        keys,
        points,
        limit: 5,
        sensitivity: 1.0,
        case: Default::default(),
        block_offensive: true,
    }
}
#[test]
fn phonetic_latin_strokes_return_indic_dictionary_outputs() {
    let s = store();
    for (lang, expected, points) in [
        ("as", "মই", vec![(290., 125.), (340., 25.), (300., 25.)]), // m o i
        (
            "bn",
            "বাংলা",
            vec![
                (210., 125.),
                (30., 75.),
                (250., 125.),
                (190., 75.),
                (350., 75.),
                (30., 75.),
            ],
        ), // b a n g l a
        (
            "hi",
            "नमस्ते",
            vec![
                (250., 125.),
                (30., 75.),
                (290., 125.),
                (30., 75.),
                (70., 75.),
                (180., 25.),
                (100., 25.),
            ],
        ), // n a m a s t e
    ] {
        let mut r = request();
        r.points = points
            .into_iter()
            .enumerate()
            .map(|(i, (x, y))| StrokePoint {
                x,
                y,
                time_ms: i as u64 * 80,
            })
            .collect();
        let result = s.gesture(&format!("in.unsigned.input.{lang}.phonetic"), &r);
        assert_eq!(
            result.candidates.first().map(|c| c.text.as_str()),
            Some(expected),
            "{lang}: {:?}",
            result
        );
    }
}
#[test]
fn independent_hello_stroke_commits_dictionary_word_with_repeated_letter() {
    let result = store().gesture("in.unsigned.input.en", &request());
    assert_eq!(
        result.candidates.first().map(|c| c.text.as_str()),
        Some("hello")
    );
}

#[test]
fn active_rectangles_control_scaled_and_split_matching() {
    let s = store();
    for scale in [0.55, 1.0, 2.0] {
        let mut r = request();
        for key in &mut r.keys {
            key.x = key.x * scale + 150.;
            key.y = key.y * scale + 300.;
            key.width *= scale;
            key.height *= scale;
        }
        for p in &mut r.points {
            p.x = p.x * scale + 150.;
            p.y = p.y * scale + 300.;
        }
        assert_eq!(
            s.gesture("in.unsigned.input.en", &r).candidates[0].text,
            "hello"
        );
    }
    let mut r = request();
    // Physically move the right half, then plot h/e/l/o in that new geometry.
    for k in &mut r.keys {
        if k.x > 195. {
            k.x += 80.;
        }
    }
    r.points = [(310., 75.), (100., 25.), (430., 75.), (420., 25.)]
        .into_iter()
        .enumerate()
        .map(|(i, (x, y))| StrokePoint {
            x,
            y,
            time_ms: i as u64 * 100,
        })
        .collect();
    assert_eq!(
        s.gesture("in.unsigned.input.en", &r).candidates[0].text,
        "hello"
    );
    for k in &mut r.keys {
        k.y += 5000.;
    }
    assert!(s.gesture("in.unsigned.input.en", &r).candidates.is_empty());
}
#[test]
fn case_applies_to_output_not_path_recognition() {
    let s = store();
    let mut r = request();
    r.case = transliterator::gesture::GestureCase::Title;
    assert_eq!(
        s.gesture("in.unsigned.input.en", &r).candidates[0].text,
        "Hello"
    );
    r.case = transliterator::gesture::GestureCase::Upper;
    assert_eq!(
        s.gesture("in.unsigned.input.en", &r).candidates[0].text,
        "HELLO"
    );
}
#[test]
fn invalid_or_tap_strokes_never_guess_a_word() {
    let s = store();
    let mut cases = vec![];
    let mut r = request();
    r.points.truncate(1);
    cases.push(r);
    let mut r = request();
    r.points[1].time_ms = 1000;
    r.points[2].time_ms = 10;
    cases.push(r);
    let mut r = request();
    r.points[1].x = f64::NAN;
    cases.push(r);
    let mut r = request();
    r.keys[0].width = 0.;
    cases.push(r);
    let mut r = request();
    r.sensitivity = f64::INFINITY;
    cases.push(r);
    let mut r = request();
    r.points = vec![
        StrokePoint {
            x: 210.,
            y: 75.,
            time_ms: 0,
        },
        StrokePoint {
            x: 215.,
            y: 76.,
            time_ms: 100,
        },
    ];
    cases.push(r);
    let mut r = request();
    r.points[3].y = -5000.;
    cases.push(r);
    for r in cases {
        assert!(s.gesture("in.unsigned.input.en", &r).candidates.is_empty());
    }
}
#[test]
fn endpoint_direction_cannot_be_overridden_by_dictionary_frequency() {
    let s = store();
    let mut r = request();
    let coordinates: Vec<_> = r.points.iter().map(|p| (p.x, p.y)).rev().collect();
    for (p, (x, y)) in r.points.iter_mut().zip(coordinates) {
        p.x = x;
        p.y = y;
    }
    assert!(!s
        .gesture("in.unsigned.input.en", &r)
        .candidates
        .iter()
        .any(|c| c.text == "hello"));
}
#[test]
fn removed_dictionary_invalidates_cached_gesture_vocabulary() {
    let mut s = store();
    assert_eq!(
        s.gesture("in.unsigned.input.en", &request()).candidates[0].text,
        "hello"
    );
    s.remove("in.unsigned.dictionary.en");
    assert!(s
        .gesture("in.unsigned.input.en", &request())
        .candidates
        .is_empty());
}
