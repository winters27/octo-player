//! Which song, and which moment of it, each ring frame holds. Filled by
//! the mixing thread from the mixer's markers; read with the audio clock to
//! answer "where are we" to within a few milliseconds.

use std::collections::VecDeque;
use std::sync::Mutex;

use crate::mixer::Marker;

/// A moment in a song.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Moment {
    pub key: u64,
    pub secs: f64,
}

#[derive(Default)]
struct Inner {
    markers: VecDeque<Marker>,
    // After a jump: show the target until the listener hears new sound.
    hold: Option<(u64, Moment)>,
    // The last answer, so the clock never runs backwards within a song.
    last: Option<Moment>,
}

#[derive(Default)]
pub struct Timeline {
    inner: Mutex<Inner>,
}

impl Timeline {
    pub fn new() -> Self {
        Self::default()
    }

    fn lock(&self) -> std::sync::MutexGuard<'_, Inner> {
        self.inner.lock().unwrap_or_else(|e| e.into_inner())
    }

    pub fn push(&self, markers: &[Marker]) {
        if markers.is_empty() {
            return;
        }
        let mut inner = self.lock();
        inner.markers.extend(markers.iter().copied());
    }

    /// A jump: until ring frame `from` is heard, the position is `moment`.
    pub fn hold(&self, from: u64, moment: Moment) {
        let mut inner = self.lock();
        inner.hold = Some((from, moment));
        inner.last = Some(moment);
    }

    /// Drops markers for frames that will never be heard: written after
    /// `heard` but before `upto`, where a jump cut them off.
    pub fn discard_unheard(&self, heard: f64, upto: u64) {
        let mut inner = self.lock();
        inner.markers.retain(|m| (m.frame as f64) <= heard || m.frame >= upto);
    }

    /// Forgets everything, as after a stop.
    pub fn clear(&self) {
        let mut inner = self.lock();
        inner.markers.clear();
        inner.hold = None;
        inner.last = None;
    }

    /// Replaces the timeline with a single held moment under one lock so concurrent
    /// readers never observe an empty gap during a device close or reopen.
    pub fn replace_with_hold(&self, from: u64, moment: Option<Moment>) {
        let mut inner = self.lock();
        inner.markers.clear();
        inner.hold = moment.map(|m| (from, m));
        inner.last = moment;
    }

    /// The markers from `after` (exclusive) up to `upto` (inclusive), for
    /// the events of songs starting. `upto` is heard, so once they are
    /// collected the markers well behind it are let go, and the timeline
    /// stays short while nothing asks where playback is.
    pub fn crossed(&self, after: f64, upto: f64, out: &mut Vec<Marker>) {
        let mut inner = self.lock();
        out.extend(
            inner.markers.iter().filter(|m| (m.frame as f64) > after && (m.frame as f64) <= upto).copied(),
        );
        trim(&mut inner, upto);
    }

    /// The moment heard at ring frame `frame`, or `None` with nothing heard.
    pub fn at(&self, frame: Option<f64>) -> Option<Moment> {
        let mut inner = self.lock();
        if let Some((from, moment)) = inner.hold {
            // Released once the new sound itself is heard: reaching the
            // cut is not enough while the song is still opening or seeking,
            // or the old song's last marker would answer for a moment.
            let heard_new = frame.is_some_and(|f| {
                f >= from as f64 && inner.markers.iter().any(|m| m.frame >= from && m.frame as f64 <= f)
            });
            if !heard_new {
                return Some(moment);
            }
            inner.hold = None;
        }
        let frame = frame?;
        let marker = *inner.markers.iter().rev().find(|m| (m.frame as f64) <= frame)?;
        let secs = marker.secs + (frame - marker.frame as f64) * marker.secs_per_frame;
        let mut moment = Moment { key: marker.key, secs: secs.max(0.0) };
        // Small backward steps from clock jitter are held; real jumps
        // (another song, a seek) come with their own marker.
        if let Some(last) = inner.last
            && last.key == moment.key
            && moment.secs < last.secs
            && last.secs - moment.secs < 0.05
        {
            moment.secs = last.secs;
        }
        inner.last = Some(moment);
        trim(&mut inner, frame);
        Some(moment)
    }

    /// The frames of the markers kept, oldest first.
    // Read only by the timeline tests, which the trim commit adds; until
    // then nothing calls it.
    #[cfg(test)]
    #[allow(dead_code)]
    pub(crate) fn marker_frames(&self) -> Vec<u64> {
        self.lock().markers.iter().map(|m| m.frame).collect()
    }
}

// Lets go of markers well behind ring frame `frame`, which is heard: a
// second of them is kept, and the one before, so a moment just behind what
// is heard still answers.
fn trim(inner: &mut Inner, frame: f64) {
    while inner.markers.len() > 1 && (inner.markers[1].frame as f64) < frame - 48_000.0 {
        inner.markers.pop_front();
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn marker(frame: u64, key: u64, secs: f64) -> Marker {
        Marker { frame, key, secs, secs_per_frame: 1.0 / 48_000.0, transition: None }
    }

    #[test]
    fn interpolates_and_never_runs_backwards() {
        let t = Timeline::new();
        t.push(&[marker(1_000, 1, 0.0), marker(49_000, 2, 0.0)]);
        assert_eq!(t.at(Some(500.0)), None);
        let a = t.at(Some(25_000.0)).unwrap();
        assert_eq!(a.key, 1);
        assert!((a.secs - 0.5).abs() < 1e-9);
        // Jitter back by 1 ms holds.
        let b = t.at(Some(24_952.0)).unwrap();
        assert_eq!(b.secs, a.secs);
        let c = t.at(Some(49_480.0)).unwrap();
        assert_eq!(c.key, 2);
        assert!((c.secs - 0.01).abs() < 1e-9);
    }

    #[test]
    fn a_hold_shows_the_target_until_it_is_heard() {
        let t = Timeline::new();
        t.push(&[marker(0, 1, 10.0)]);
        t.hold(10_000, Moment { key: 1, secs: 42.0 });
        assert_eq!(t.at(Some(5_000.0)).unwrap().secs, 42.0);
        t.push(&[marker(10_000, 1, 42.0)]);
        assert!((t.at(Some(10_480.0)).unwrap().secs - 42.01).abs() < 1e-9);
    }

    #[test]
    fn a_hold_outlasts_the_cut_until_new_sound_is_heard() {
        let t = Timeline::new();
        t.push(&[marker(0, 1, 0.0)]);
        t.hold(10_000, Moment { key: 1, secs: 98.5 });
        // The cut is reached, but the song is still seeking: no new sound.
        assert_eq!(t.at(Some(10_200.0)).unwrap().secs, 98.5);
        t.push(&[marker(10_200, 1, 98.5)]);
        assert_eq!(t.at(Some(10_100.0)).unwrap().secs, 98.5);
        assert!((t.at(Some(10_680.0)).unwrap().secs - 98.51).abs() < 1e-9);
    }

    #[test]
    fn discard_unheard_clear_and_replace_with_hold_maintain_invariants() {
        let t = Timeline::new();
        t.push(&[marker(0, 1, 0.0), marker(100, 1, 1.0), marker(200, 2, 0.0), marker(300, 3, 0.0)]);
        // Drop markers strictly between heard (100) and upto (300): keeps 0, 100, and 300; drops 200.
        t.discard_unheard(100.0, 300);
        assert_eq!(t.marker_frames(), vec![0, 100, 300]);

        // replace_with_hold drops old markers and holds the target even with no frame.
        t.replace_with_hold(500, Some(Moment { key: 7, secs: 12.5 }));
        assert!(t.marker_frames().is_empty());
        assert_eq!(t.at(None), Some(Moment { key: 7, secs: 12.5 }));
        assert_eq!(t.at(Some(499.0)), Some(Moment { key: 7, secs: 12.5 }));

        // clear forgets markers, hold, and last.
        t.clear();
        assert!(t.marker_frames().is_empty());
        assert_eq!(t.at(None), None);
        assert_eq!(t.at(Some(500.0)), None);
    }
}
