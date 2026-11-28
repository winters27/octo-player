//! The engine's event queue: other events in order, a position waiting last
//! replaced by the newer one, and the count of what waits.

use std::sync::atomic::Ordering;
use std::thread;
use std::time::{Duration, Instant};

use crate::api::{Engine, EngineEvent, QueuedCounts};
use crate::events::{EventReceiver, channel};

fn position(id: &str, ms: f64) -> EngineEvent {
    EngineEvent::Position { item_id: id.into(), position_ms: ms }
}

fn started(id: &str) -> EngineEvent {
    EngineEvent::TrackStarted { item_id: id.into(), index: 1, info: None }
}

// Everything the queue delivers until its sender is gone.
fn drain(rx: &EventReceiver) -> Vec<EngineEvent> {
    let mut all = Vec::new();
    while let Some(event) = rx.recv() {
        all.push(event);
    }
    all
}

// The places of the positions for `id`, failing on any other event.
fn places(events: &[EngineEvent], id: &str) -> Vec<f64> {
    events
        .iter()
        .map(|e| match e {
            EngineEvent::Position { item_id, position_ms } if item_id == id => *position_ms,
            other => panic!("{other:?} among the positions of {id}"),
        })
        .collect()
}

// A listener that is stopped while a whole song's positions arrive gets the
// newest place of the song, its next song's start, and that song's newest.
#[test]
fn positions_waiting_last_merge_and_keep_their_place() {
    let (tx, rx, _) = channel();
    for n in 0..10_000 {
        tx.send(position("a", n as f64));
    }
    tx.send(started("b"));
    for n in 0..10_000 {
        tx.send(position("b", n as f64));
    }
    drop(tx);
    let got = drain(&rx);
    assert_eq!(got.len(), 3, "delivered {} events", got.len());
    assert_eq!(got, vec![position("a", 9_999.0), started("b"), position("b", 9_999.0)]);
}

// A listener reading while positions arrive sees each song's places in
// order, all of them before the next song's start, ending at the newest.
#[test]
fn a_listener_reading_while_positions_arrive_sees_them_in_order() {
    let (tx, rx, _) = channel();
    let reader = thread::spawn(move || drain(&rx));
    for n in 0..10_000 {
        tx.send(position("a", n as f64));
    }
    tx.send(started("b"));
    for n in 0..10_000 {
        tx.send(position("b", n as f64));
    }
    drop(tx);
    let got = reader.join().unwrap();
    let starts = got.iter().filter(|e| matches!(e, EngineEvent::TrackStarted { .. })).count();
    assert_eq!(starts, 1);
    let at = got.iter().position(|e| *e == started("b")).unwrap();
    let a = places(&got[..at], "a");
    let b = places(&got[at + 1..], "b");
    assert!(a.windows(2).all(|w| w[0] < w[1]), "song a out of order: {a:?}");
    assert!(b.windows(2).all(|w| w[0] < w[1]), "song b out of order: {b:?}");
    assert_eq!(a.last(), Some(&9_999.0));
    assert_eq!(b.last(), Some(&9_999.0));
}

// Sending to a listener that has stopped never blocks and never piles up.
#[test]
fn sending_to_a_stopped_listener_never_piles_up() {
    let (tx, rx, waiting) = channel();
    for n in 0..10_000 {
        tx.send(position("a", n as f64));
    }
    tx.send(started("b"));
    for n in 0..10_000 {
        tx.send(position("b", n as f64));
    }
    let queued = waiting.load(Ordering::SeqCst);
    assert!(queued <= 3, "{queued} events waiting");
    drop(rx);
}

// The count rises as events are queued, a merged position adds nothing, and
// it falls back to 0 as they are taken.
#[test]
fn the_waiting_count_rises_and_falls_with_the_queue() {
    let (tx, rx, waiting) = channel();
    tx.send(started("a"));
    tx.send(position("a", 1.0));
    tx.send(position("a", 2.0));
    assert_eq!(waiting.load(Ordering::SeqCst), 2);
    tx.send(started("b"));
    assert_eq!(waiting.load(Ordering::SeqCst), 3);
    assert_eq!(rx.recv(), Some(started("a")));
    assert_eq!(waiting.load(Ordering::SeqCst), 2);
    assert_eq!(rx.recv(), Some(position("a", 2.0)));
    assert_eq!(rx.recv(), Some(started("b")));
    assert_eq!(waiting.load(Ordering::SeqCst), 0);
}

// Two queues filled at once on two threads each count only their own.
#[test]
fn two_queues_count_apart() {
    let fill = |n: usize| {
        thread::spawn(move || {
            let (tx, _rx, waiting) = channel();
            for i in 0..n {
                tx.send(started(&i.to_string()));
            }
            waiting.load(Ordering::SeqCst)
        })
    };
    let a = fill(1_000);
    let b = fill(500);
    assert_eq!(a.join().unwrap(), 1_000);
    assert_eq!(b.join().unwrap(), 500);
}

// With the event thread gone, a send is dropped and counts nothing.
#[test]
fn a_queue_with_no_reader_counts_nothing() {
    let (tx, rx, waiting) = channel();
    drop(rx);
    tx.send(started("a"));
    tx.send(position("a", 1.0));
    assert_eq!(waiting.load(Ordering::SeqCst), 0);
}

// An idle engine has nothing waiting in either queue.
#[test]
fn an_idle_engine_has_nothing_queued() {
    let engine = Engine::new_silent();
    let until = Instant::now() + Duration::from_secs(10);
    while engine.queued() != (QueuedCounts { events: 0, commands: 0 }) {
        assert!(Instant::now() < until, "still queued: {:?}", engine.queued());
        thread::sleep(Duration::from_millis(5));
    }
    engine.shutdown();
}
