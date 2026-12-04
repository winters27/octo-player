use octo_audio::panic_note::{self, PanicHeader};

#[test]
fn a_panic_in_a_thread_writes_one_note_and_a_repeat_writes_none() {
    let dir = std::env::temp_dir().join(format!("octo-panic-note-{}", std::process::id()));
    std::fs::create_dir_all(&dir).unwrap();
    panic_note::install(
        &dir,
        PanicHeader {
            version: "t".into(),
            build: "b".into(),
            os: "os".into(),
            pid: 1,
            process_start_ms: 2,
            zone: "UTC".into(),
        },
    );
    for _ in 0..3 {
        let h = std::thread::Builder::new()
            .name("probe".into())
            .spawn(|| {
                let _ = std::panic::catch_unwind(|| {
                    panic!("probe boom");
                });
            })
            .unwrap();
        h.join().unwrap();
    }
    let notes: Vec<_> = std::fs::read_dir(&dir)
        .unwrap()
        .filter_map(|e| e.ok())
        .map(|e| e.path())
        .filter(|p| p.extension().map(|x| x == "txt").unwrap_or(false))
        .collect();
    assert_eq!(notes.len(), 1, "three panics from one place write one note");
    assert_eq!(panic_note::written(), 1);
    let text = std::fs::read_to_string(&notes[0]).unwrap();
    assert!(text.starts_with("OCTO-ENGINE-PANIC 1\n"));
    assert!(text.contains("message=probe boom"));
    assert!(text.contains("thread=probe"));
    assert!(!dir.read_dir().unwrap().any(|e| e.unwrap().path().to_string_lossy().ends_with(".part")));
    let counts = panic_note::counts();
    assert_eq!(counts.len(), 1);
    assert_eq!(counts[0].1, 3);
    let _ = std::fs::remove_dir_all(&dir);
}
