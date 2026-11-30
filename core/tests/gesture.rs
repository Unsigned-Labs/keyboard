use transliterator::{PackStore, gesture::{GestureRequest, GestureKey, StrokePoint}};

fn store() -> PackStore {
    let mut s = PackStore::new();
    for id in ["in.unsigned.layout.qwerty", "in.unsigned.dictionary.en", "in.unsigned.input.en"] {
        let dir = std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("../packs").join(id);
        let manifest: transliterator::format::Manifest = serde_json::from_slice(&std::fs::read(dir.join("pack.json")).unwrap()).unwrap();
        let mut files = vec![("pack.json".into(), std::fs::read(dir.join("pack.json")).unwrap())];
        for f in manifest.files { files.push((f.path.clone(), std::fs::read(dir.join(f.path)).unwrap())); }
        s.load(&transliterator::format::container::write_zip(&files).unwrap()).unwrap();
    }
    s
}
fn request() -> GestureRequest {
    let mut keys = vec![];
    for (row, text, offset) in [(0,"qwertyuiop",0.0),(1,"asdfghjkl",0.25),(2,"zxcvbnm",0.75)] {
        for (i,c) in text.chars().enumerate() { keys.push(GestureKey { text:c.to_string(), x:(i as f64+offset)*40.0, y:row as f64*50.0, width:40.0,height:50.0 }); }
    }
    // Independently hand-plotted h -> e -> l -> o. Repeated l needs no extra motion.
    let points = [(210.,75.),(160.,50.),(100.,25.),(180.,50.),(270.,75.),(340.,75.),(340.,25.)].into_iter().enumerate().map(|(i,(x,y))|StrokePoint{x,y,time_ms:i as u64*60}).collect();
    GestureRequest { keys, points, limit:5, sensitivity:1.0, case:Default::default(), block_offensive:true }
}
#[test]
fn independent_hello_stroke_commits_dictionary_word_with_repeated_letter() {
    let result = store().gesture("in.unsigned.input.en", &request());
    assert_eq!(result.candidates.first().map(|c|c.text.as_str()), Some("hello"));
}
