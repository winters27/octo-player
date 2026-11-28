//! The display events the hidden window sends, as numbers the app reads: a
//! display mode packed into one value, and the console display's power
//! state. Plain arithmetic, so it is built and tested on every system; only
//! Windows sends these events.

#![cfg_attr(not(windows), allow(dead_code))]

/// A display mode as one event value: the width at bit 40 and the height at
/// bit 24 (16 bits each), the bits per pixel at bit 16 (8 bits) and the
/// refresh rate in hertz at bit 0 (16 bits). Each is held to its field's
/// largest value, so the value is never negative.
pub fn pack_mode(width: u32, height: u32, bits: u32, hertz: u32) -> i64 {
    let width = i64::from(width.min(0xFFFF));
    let height = i64::from(height.min(0xFFFF));
    let bits = i64::from(bits.min(0xFF));
    let hertz = i64::from(hertz.min(0xFFFF));
    (width << 40) | (height << 24) | (bits << 16) | hertz
}

/// The width, height, bits per pixel and rate that `pack_mode` packed.
#[cfg(test)]
pub fn unpack_mode(value: i64) -> (u32, u32, u32, u32) {
    let field = |shift: u32, mask: i64| ((value >> shift) & mask) as u32;
    (field(40, 0xFFFF), field(24, 0xFFFF), field(16, 0xFF), field(0, 0xFFFF))
}

/// The console display's power state as an event value (0 off, 1 on, 2
/// dimmed), from a power setting message. Only a message about the console
/// display that carries exactly four bytes is read, and only then is `read`
/// asked for those bytes. Any other value gives none.
pub fn power_state(console_display: bool, length: u32, read: impl FnOnce() -> u32) -> Option<i64> {
    if !console_display || length != 4 {
        return None;
    }
    match read() {
        state @ 0..=2 => Some(i64::from(state)),
        _ => None,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_mode_keeps_its_rate() {
        assert_eq!(pack_mode(2560, 1440, 32, 144), 2_814_773_928_394_896);
        assert_eq!(pack_mode(2560, 1440, 32, 59), 2_814_773_928_394_811);
        assert_ne!(
            pack_mode(2560, 1440, 32, 144),
            pack_mode(2560, 1440, 32, 59),
            "a change of rate alone reads as a change"
        );
        assert_eq!(unpack_mode(pack_mode(1080, 1920, 32, 60)), (1080, 1920, 32, 60));
    }

    #[test]
    fn each_field_is_held_to_its_room() {
        assert_eq!(unpack_mode(pack_mode(70_000, 1, 300, 70_000)), (0xFFFF, 1, 0xFF, 0xFFFF));
        assert!(pack_mode(u32::MAX, u32::MAX, u32::MAX, u32::MAX) > 0, "never negative");
    }

    #[test]
    fn the_power_state_is_read_only_from_its_own_setting() {
        assert_eq!(power_state(true, 4, || 0), Some(0));
        assert_eq!(power_state(true, 4, || 1), Some(1));
        assert_eq!(power_state(true, 4, || 2), Some(2));
        assert_eq!(power_state(true, 4, || 3), None);
        assert_eq!(power_state(false, 4, || panic!("another setting's bytes were read")), None);
        assert_eq!(power_state(true, 2, || panic!("a short setting's bytes were read")), None);
        assert_eq!(power_state(true, 8, || panic!("a long setting's bytes were read")), None);
    }
}
