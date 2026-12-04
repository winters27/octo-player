//! Panic notes: one small text file per distinct panic place, so a panic the
//! engine caught inside its own threads still reaches the desktop's crash
//! reports. The hook never blocks and never panics.
#![deny(
    clippy::unwrap_used,
    clippy::expect_used,
    clippy::panic,
    clippy::indexing_slicing,
    clippy::string_slice
)]

use std::backtrace::Backtrace;
use std::fs::OpenOptions;
use std::io::Write;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU32, AtomicU64, Ordering};
use std::sync::{Mutex, OnceLock};
use std::time::{SystemTime, UNIX_EPOCH};

pub const SLOTS: usize = 64;
pub const NOTES_PER_RUN: u32 = 20;
const NOTE_LIMIT: usize = 60 * 1024;

#[derive(Clone, Debug, uniffi::Record)]
pub struct PanicHeader {
    pub version: String,
    pub build: String,
    pub os: String,
    pub pid: u32,
    pub process_start_ms: u64,
    pub zone: String,
}

struct Config {
    folder: PathBuf,
    header: PanicHeader,
}

static CONFIG: OnceLock<Config> = OnceLock::new();
static WRITTEN: AtomicU32 = AtomicU32::new(0);
static NOTE_SEQ: AtomicU64 = AtomicU64::new(0);

pub struct SlotTable {
    keys: [AtomicU64; SLOTS],
    counts: [AtomicU32; SLOTS + 1],
    places: [OnceLock<String>; SLOTS + 1],
}

impl SlotTable {
    pub const fn new() -> Self {
        Self {
            keys: [const { AtomicU64::new(0) }; SLOTS],
            counts: [const { AtomicU32::new(0) }; SLOTS + 1],
            places: [const { OnceLock::new() }; SLOTS + 1],
        }
    }

    // The slot for a place, claimed on first sight. Returns the slot index
    // and whether this call claimed it. A full table lands on the overflow
    // slot, which is never "first".
    pub fn claim(&self, key: u64, place: &str) -> (usize, bool) {
        let key = key.max(1);
        for (i, slot) in self.keys.iter().enumerate() {
            match slot.compare_exchange(0, key, Ordering::AcqRel, Ordering::Acquire) {
                Ok(_) => {
                    if let Some(p) = self.places.get(i) {
                        let _ = p.set(place.to_string());
                    }
                    if let Some(c) = self.counts.get(i) {
                        c.fetch_add(1, Ordering::AcqRel);
                    }
                    return (i, true);
                }
                Err(current) if current == key => {
                    if let Some(c) = self.counts.get(i) {
                        c.fetch_add(1, Ordering::AcqRel);
                    }
                    return (i, false);
                }
                Err(_) => {}
            }
        }
        if let Some(c) = self.counts.get(SLOTS) {
            c.fetch_add(1, Ordering::AcqRel);
        }
        if let Some(p) = self.places.get(SLOTS) {
            let _ = p.set("other places".to_string());
        }
        (SLOTS, false)
    }

    pub fn snapshot(&self) -> Vec<(String, u32)> {
        let mut out = Vec::new();
        for (i, c) in self.counts.iter().enumerate() {
            let n = c.load(Ordering::Acquire);
            if n == 0 {
                continue;
            }
            if let Some(place) = self.places.get(i).and_then(|p| p.get()) {
                out.push((place.clone(), n));
            }
        }
        out
    }
}

impl Default for SlotTable {
    fn default() -> Self {
        Self::new()
    }
}

type PreviousHook = Box<dyn Fn(&std::panic::PanicHookInfo<'_>) + Send + Sync>;

static TABLE: SlotTable = SlotTable::new();
static PREVIOUS: Mutex<Option<PreviousHook>> = Mutex::new(None);

pub fn fnv1a(text: &str) -> u64 {
    let mut h: u64 = 0xcbf29ce484222325;
    for b in text.bytes() {
        h ^= u64::from(b);
        h = h.wrapping_mul(0x100000001b3);
    }
    h
}

pub fn written() -> u32 {
    WRITTEN.load(Ordering::Acquire)
}

pub fn counts() -> Vec<(String, u32)> {
    TABLE.snapshot()
}

// Installs the hook once. A second call keeps the first folder.
pub fn install(folder: &Path, header: PanicHeader) {
    if CONFIG.set(Config { folder: folder.to_path_buf(), header }).is_err() {
        return;
    }
    let previous = std::panic::take_hook();
    if let Ok(mut slot) = PREVIOUS.lock() {
        *slot = Some(previous);
    }
    std::panic::set_hook(Box::new(|info| {
        let _ = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| on_panic(info)));
        if let Ok(slot) = PREVIOUS.lock()
            && let Some(previous) = slot.as_ref()
        {
            previous(info);
        }
    }));
}

fn on_panic(info: &std::panic::PanicHookInfo<'_>) {
    let Some(config) = CONFIG.get() else { return };
    let (file, line, col) = match info.location() {
        Some(l) => (l.file().to_string(), l.line(), l.column()),
        None => ("unknown".to_string(), 0, 0),
    };
    let place = format!("{file}:{line}:{col}");
    let (_, first) = TABLE.claim(fnv1a(&place), &place);
    if !first {
        return;
    }
    if WRITTEN.load(Ordering::Acquire) >= NOTES_PER_RUN {
        return;
    }
    let message = if let Some(s) = info.payload().downcast_ref::<&str>() {
        (*s).to_string()
    } else if let Some(s) = info.payload().downcast_ref::<String>() {
        s.clone()
    } else {
        "panic with a non-text payload".to_string()
    };
    let thread = std::thread::current();
    let name = thread.name().unwrap_or("unnamed").to_string();
    let backtrace = Backtrace::force_capture().to_string();
    let now_ms = SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_millis() as u64).unwrap_or(0);
    let h = &config.header;
    let mut text = String::new();
    text.push_str("OCTO-ENGINE-PANIC 1\n");
    for (k, v) in [
        ("version", h.version.as_str()),
        ("build", h.build.as_str()),
        ("os", h.os.as_str()),
        ("zone", h.zone.as_str()),
        ("thread", name.as_str()),
        ("location", place.as_str()),
    ] {
        text.push_str(&format!("{k}={}\n", one_line(v)));
    }
    text.push_str(&format!("pid={}\n", h.pid));
    text.push_str(&format!("process_start_ms={}\n", h.process_start_ms));
    text.push_str(&format!("at_ms={now_ms}\n"));
    text.push_str(&format!("message={}\n", one_line(&message)));
    text.push_str("backtrace:\n");
    text.push_str(&backtrace);
    cut(&mut text, NOTE_LIMIT);
    let n = NOTE_SEQ.fetch_add(1, Ordering::AcqRel);
    let base = format!("engine-panic-{now_ms}-{n}.txt");
    let part = config.folder.join(format!("{base}.part"));
    let done = config.folder.join(&base);
    let opened = OpenOptions::new().write(true).create_new(true).open(&part);
    let Ok(mut f) = opened else { return };
    if f.write_all(text.as_bytes()).is_err() || f.flush().is_err() {
        let _ = std::fs::remove_file(&part);
        return;
    }
    drop(f);
    if std::fs::rename(&part, &done).is_ok() {
        WRITTEN.fetch_add(1, Ordering::AcqRel);
    } else {
        let _ = std::fs::remove_file(&part);
    }
}

fn one_line(s: &str) -> String {
    s.chars().map(|c| if c == '\n' || c == '\r' { ' ' } else { c }).take(1000).collect()
}

// Cuts to at most `max` bytes on a character boundary.
fn cut(text: &mut String, max: usize) {
    if text.len() <= max {
        return;
    }
    let mut end = max;
    while end > 0 && !text.is_char_boundary(end) {
        end -= 1;
    }
    text.truncate(end);
}

#[cfg(test)]
#[allow(
    clippy::unwrap_used,
    clippy::expect_used,
    clippy::panic,
    clippy::indexing_slicing,
    clippy::string_slice
)]
mod tests {
    use super::*;

    #[test]
    fn a_place_claims_one_slot_and_counts_repeats() {
        let t = SlotTable::new();
        assert_eq!(t.claim(fnv1a("a.rs:1:1"), "a.rs:1:1"), (0, true));
        assert_eq!(t.claim(fnv1a("a.rs:1:1"), "a.rs:1:1"), (0, false));
        assert_eq!(t.claim(fnv1a("b.rs:2:2"), "b.rs:2:2"), (1, true));
        assert_eq!(t.snapshot(), vec![("a.rs:1:1".to_string(), 2), ("b.rs:2:2".to_string(), 1)]);
    }

    #[test]
    fn a_full_table_counts_on_the_overflow_slot() {
        let t = SlotTable::new();
        for i in 0..SLOTS {
            let p = format!("f.rs:{i}:1");
            assert!(t.claim(fnv1a(&p), &p).1);
        }
        let (slot, first) = t.claim(fnv1a("late.rs:1:1"), "late.rs:1:1");
        assert_eq!(slot, SLOTS);
        assert!(!first);
        let snap = t.snapshot();
        assert_eq!(snap.last().unwrap(), &("other places".to_string(), 1));
    }

    #[test]
    fn cut_never_splits_a_character() {
        let mut s = "aé".repeat(10);
        cut(&mut s, 4);
        assert!(s.len() <= 4);
        assert!(s.is_char_boundary(s.len()));
    }

    #[test]
    fn one_line_removes_newlines_and_caps_at_a_thousand() {
        let s = one_line(&format!("a\nb{}", "x".repeat(2000)));
        assert!(!s.contains('\n'));
        assert_eq!(s.chars().count(), 1000);
    }
}
