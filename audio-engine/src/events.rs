//! The engine's events on their way from the player thread to the event
//! thread, which hands them to the listener in the order they were sent.

use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{Arc, Mutex, MutexGuard};

use crossbeam_channel::{Receiver, Sender, unbounded};

use crate::api::EngineEvent;

// One queued event. The event thread takes it out, leaving the slot empty.
type Slot = Arc<Mutex<Option<EngineEvent>>>;

/// The player thread's end of the queue, its only sender.
pub struct EventSender {
    queue: Sender<Slot>,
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
    let tx = EventSender { queue: sender, waiting: waiting.clone() };
    let rx = EventReceiver { queue: receiver, waiting: waiting.clone() };
    (tx, rx, waiting)
}

fn lock<T>(mutex: &Mutex<T>) -> MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(|e| e.into_inner())
}

impl EventSender {
    /// Queues `event` and returns at once. Once the event thread is gone,
    /// events are dropped.
    pub fn send(&self, event: EngineEvent) {
        self.put(Arc::new(Mutex::new(Some(event))));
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
