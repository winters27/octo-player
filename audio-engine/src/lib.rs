//! The audio engine for the Octo desktop app.

uniffi::setup_scaffolding!();

pub mod api;
pub mod automix;
pub mod crossfade;
pub mod deck;
pub mod decode;
pub mod error;
pub mod events;
pub mod fifo;
pub mod hooks;
pub mod lane;
pub mod live;
pub mod mixer;
pub mod nvidia_profile;
#[cfg(feature = "opus")]
pub mod opus;
pub mod output;
pub mod pace;
pub mod panic_note;
pub mod player;
pub mod process_stats;
pub mod scout;
pub mod sound;
pub mod source;
pub mod timeline;
pub mod video;

pub use api::{Engine, EngineEvent, EngineListener, QueueItem};
pub use automix::AutomixSettings;

#[cfg(test)]
mod testing;
#[cfg(test)]
mod tests;

#[derive(uniffi::Record)]
pub struct PanicCount {
    pub location: String,
    pub count: u32,
}

// Where panic notes go, and what each one says about this run. Called once,
// before the first engine is opened.
#[uniffi::export]
pub fn set_panic_note_folder(path: String, header: panic_note::PanicHeader) {
    let _ = std::fs::create_dir_all(&path);
    panic_note::install(std::path::Path::new(&path), header);
}

#[uniffi::export]
pub fn panic_notes_written() -> u32 {
    panic_note::written()
}

#[uniffi::export]
pub fn engine_panic_counts() -> Vec<PanicCount> {
    panic_note::counts().into_iter().map(|(location, count)| PanicCount { location, count }).collect()
}

// Panics on purpose, inside a worker-shaped call, so the crash test sees a
// note with this crate's frames in it. Reached only by `--crash-test`.
#[uniffi::export]
#[allow(clippy::expect_used, clippy::unnecessary_literal_unwrap)]
pub fn crash_test_panic() {
    let r = std::panic::catch_unwind(|| {
        let none: Option<u8> = None;
        none.expect("crash test panic")
    });
    let _ = r;
}
