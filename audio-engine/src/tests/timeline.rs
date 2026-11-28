//! The timeline lets go of markers well behind what is heard as it is heard,
//! and still crosses every marker a heard stretch passes.

use crate::mixer::Marker;
use crate::timeline::Timeline;

const RATE: f64 = 48_000.0;

fn marker(frame: u64) -> Marker {
    Marker { frame, key: 1, secs: frame as f64 / RATE, secs_per_frame: 1.0 / RATE, transition: None }
}

// Ten seconds of one song, a marker every half second.
fn ten_seconds() -> Timeline {
    let t = Timeline::new();
    let markers: Vec<Marker> = (0..20).map(|n| marker(n * 24_000)).collect();
    t.push(&markers);
    t
}

// Hearing five seconds, with nothing asking where playback is, keeps a
// second behind and the marker before it.
#[test]
fn hearing_lets_go_of_markers_well_behind() {
    let t = ten_seconds();
    t.crossed(0.0, 240_000.0, &mut Vec::new());
    let frames = t.marker_frames();
    assert_eq!(frames.first(), Some(&168_000), "kept {frames:?}");
    assert_eq!(frames.len(), 13, "kept {frames:?}");
}

// A moment just behind what is heard answers as it did before the trim.
#[test]
fn a_moment_just_behind_what_is_heard_still_answers() {
    let trimmed = ten_seconds();
    trimmed.crossed(0.0, 240_000.0, &mut Vec::new());
    let fresh = ten_seconds();
    let moment = trimmed.at(Some(239_000.0));
    assert_eq!(moment, fresh.at(Some(239_000.0)));
    assert_eq!(moment.map(|m| m.key), Some(1));
}

// Three seconds heard at once after a stall cross every marker in them,
// even those the trim then lets go.
#[test]
fn a_jump_after_a_stall_crosses_every_marker_before_letting_go() {
    let t = ten_seconds();
    t.crossed(0.0, 48_000.0, &mut Vec::new());
    let mut crossed = Vec::new();
    t.crossed(48_000.0, 192_000.0, &mut crossed);
    let frames: Vec<u64> = crossed.iter().map(|m| m.frame).collect();
    assert_eq!(frames, vec![72_000, 96_000, 120_000, 144_000, 168_000, 192_000]);
}
