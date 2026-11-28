//! The engine's events on their way from the player thread to the event
//! thread, which hands them to the listener in the order they were sent. A
//! `Position` still waiting last in the queue is replaced by a newer one
//! instead of queued behind it, so a listener that is slow or stopped for a
//! while finds at most one position behind each other event.

use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{Arc, Mutex, MutexGuard};

use crossbeam_channel::{Receiver, Sender, unbounded};

use crate::api::EngineEvent;

// One queued event. The event thread takes it out, leaving the slot empty.
type Slot = Arc<Mutex<Option<EngineEvent>>>;

/// The player thread's end of the queue, its only sender.
pub struct EventSender {
    queue: Sender<Slot>,
    // The slot of the last event queued, while that event is a position.
    last: Mutex<Option<Slot>>,
    waiting: Arc<AtomicUsize>,
}

/// The event thread's end of the queue.
pub struct EventReceiver {
    queue: Receiver<Slot>,
    waiting: Arc<AtomicUsize>,
}

/// A new queue, and the count of events waiting in it for the event thread.
pub fn channel() -> (EventSender, EventReceiver, Arc<AtomicUsize>) {
    let (sender, receiver) = unbounded();
    let waiting = Arc::new(AtomicUsize::new(0));
    let tx = EventSender { queue: sender, last: Mutex::new(None), waiting: waiting.clone() };
    let rx = EventReceiver { queue: receiver, waiting: waiting.clone() };
    (tx, rx, waiting)
}

fn lock<T>(mutex: &Mutex<T>) -> MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(|e| e.into_inner())
}

impl EventSender {
    /// Queues `event` and returns at once. A position given while the last
    /// event queued is a position not yet taken replaces that one's place
    /// instead. Once the event thread is gone, events are dropped.
    pub fn send(&self, event: EngineEvent) {
        let mut last = lock(&self.last);
        if !matches!(event, EngineEvent::Position { .. }) {
            *last = None;
            self.put(Arc::new(Mutex::new(Some(event))));
            return;
        }
        if let Some(slot) = last.as_ref() {
            let mut waiting = lock(slot);
            if waiting.is_some() {
                *waiting = Some(event);
                return;
            }
        }
        let slot: Slot = Arc::new(Mutex::new(Some(event)));
        *last = if self.put(slot.clone()) { Some(slot) } else { None };
    }

    // Counted before it is queued, so the event thread never takes one off
    // the count before it was put on. False when the event thread is gone.
    fn put(&self, slot: Slot) -> bool {
        self.waiting.fetch_add(1, Ordering::SeqCst);
        if self.queue.send(slot).is_ok() {
            return true;
        }
        self.waiting.fetch_sub(1, Ordering::SeqCst);
        false
    }
}

impl EventReceiver {
    /// The next event, waiting for one; `None` once the sender is gone and
    /// every event sent has been taken.
    pub fn recv(&self) -> Option<EngineEvent> {
        loop {
            let slot = self.queue.recv().ok()?;
            self.waiting.fetch_sub(1, Ordering::SeqCst);
            if let Some(event) = lock(&slot).take() {
                return Some(event);
            }
        }
    }
}
