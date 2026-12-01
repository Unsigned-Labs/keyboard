//! cargo run --example suggest -- <input method id> <word>...
//! Prints the candidates for each word using the default packs in $UNSIGNED_PACK_SOURCES.

use transliterator::format::Pack;

fn main() {
    let mut args = std::env::args().skip(1);
    let im = args.next().expect("input method id");
    let mut store = transliterator::PackStore::new();
    let root = transliterator::format::sources::default_packs().unwrap_or_else(|e| panic!("{e}"));
    for entry in std::fs::read_dir(root).unwrap().flatten() {
        let dir = entry.path();
        if dir.join("pack.json").is_file() {
            store.insert(Pack::from_files(|path| std::fs::read(dir.join(path)).ok()).unwrap());
        }
    }
    for word in args {
        let start = std::time::Instant::now();
        let c = store.candidates(&im, &word, 8);
        let took = start.elapsed();
        let list: Vec<String> = c.iter().map(|c| format!("{} ({:?})", c.text, c.kind)).collect();
        println!("{word:>12} [{took:.1?}] {}", list.join(", "));
    }
}
