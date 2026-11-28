//! Windows: the System Media Transport Controls, the panel behind the media
//! keys, the volume flyout, the lock screen and Bluetooth headset buttons.
//!
//! A desktop app reaches them through a window of its own. This library
//! makes a hidden one on its own thread, so they keep working while Octo's
//! window is closed to the tray, and that window also hears the machine
//! going to sleep and waking, a display changing mode, and the console
//! display going off, on or dim.

use std::cell::Cell;
use std::panic::{AssertUnwindSafe, catch_unwind};
use std::sync::Mutex;
use std::sync::mpsc;
use std::thread;

use windows::Foundation::{TimeSpan, TypedEventHandler};
use windows::Media::Control::GlobalSystemMediaTransportControlsSessionManager;
use windows::Media::{
    MediaPlaybackStatus, MediaPlaybackType, PlaybackPositionChangeRequestedEventArgs,
    SystemMediaTransportControls, SystemMediaTransportControlsButton,
    SystemMediaTransportControlsButtonPressedEventArgs, SystemMediaTransportControlsTimelineProperties,
};
use windows::Storage::Streams::{DataWriter, InMemoryRandomAccessStream, RandomAccessStreamReference};
use windows::Win32::Foundation::{HANDLE, HWND, LPARAM, LRESULT, WPARAM};
use windows::Win32::Graphics::Gdi::{DEVMODEW, ENUM_CURRENT_SETTINGS, EnumDisplaySettingsW};
use windows::Win32::System::Com::CoIncrementMTAUsage;
use windows::Win32::System::LibraryLoader::GetModuleHandleW;
use windows::Win32::System::Power::{
    HPOWERNOTIFY, POWERBROADCAST_SETTING, RegisterPowerSettingNotification,
    UnregisterPowerSettingNotification,
};
use windows::Win32::System::WinRT::ISystemMediaTransportControlsInterop;
use windows::Win32::UI::WindowsAndMessaging::{
    CreateWindowExW, DEVICE_NOTIFY_WINDOW_HANDLE, DefWindowProcW, DestroyWindow, DispatchMessageW,
    GetMessageW, MSG, PBT_APMRESUMEAUTOMATIC, PBT_APMSUSPEND, PBT_POWERSETTINGCHANGE, PostMessageW,
    PostQuitMessage, RegisterClassW, TranslateMessage, WINDOW_EX_STYLE, WM_CLOSE, WM_DESTROY,
    WM_DISPLAYCHANGE, WM_POWERBROADCAST, WNDCLASSW, WS_OVERLAPPEDWINDOW,
};
use windows::core::{GUID, HSTRING, PCWSTR, Ref, w};

use crate::{
    EVENT_DISPLAY_MODE, EVENT_DISPLAY_STATE, EVENT_NEXT, EVENT_PAUSE, EVENT_PLAY, EVENT_PREVIOUS, EVENT_SEEK,
    EVENT_SLEEP, EVENT_STOP, EVENT_WAKE, NOT_STARTED, Status, Track, display, emit,
};

struct Controls {
    smtc: SystemMediaTransportControls,
    window: isize,
    button_token: i64,
    seek_token: i64,
    // The song's length, which the timeline needs with every position.
    duration_ms: i64,
}

// The controls are agile WinRT objects, and every call to them is made
// under the lock below.
unsafe impl Send for Controls {}

static CONTROLS: Mutex<Option<Controls>> = Mutex::new(None);

fn code(error: windows::core::Error) -> i32 {
    error.code().0
}

fn with_controls<T>(work: impl FnOnce(&mut Controls) -> windows::core::Result<T>) -> Result<T, i32> {
    let mut guard = CONTROLS.lock().unwrap_or_else(|e| e.into_inner());
    let controls = guard.as_mut().ok_or(NOT_STARTED)?;
    work(controls).map_err(code)
}

pub fn start() -> Result<(), i32> {
    let mut guard = CONTROLS.lock().unwrap_or_else(|e| e.into_inner());
    if guard.is_some() {
        return Ok(());
    }
    // Keeps a multithreaded apartment alive for the whole process, so any
    // thread that calls in can use WinRT without setting it up first.
    unsafe { CoIncrementMTAUsage() }.map_err(code)?;
    let window = hidden_window()?;
    let controls = connect(HWND(window as *mut _)).map_err(|e| {
        close_window(window);
        code(e)
    })?;
    *guard = Some(Controls { window, ..controls });
    Ok(())
}

fn connect(window: HWND) -> windows::core::Result<Controls> {
    let interop =
        windows::core::factory::<SystemMediaTransportControls, ISystemMediaTransportControlsInterop>()?;
    let smtc: SystemMediaTransportControls = unsafe { interop.GetForWindow(window)? };
    smtc.SetIsEnabled(true)?;
    smtc.SetIsPlayEnabled(true)?;
    smtc.SetIsPauseEnabled(true)?;
    smtc.SetIsStopEnabled(true)?;
    smtc.SetIsNextEnabled(false)?;
    smtc.SetIsPreviousEnabled(false)?;
    smtc.SetPlaybackStatus(MediaPlaybackStatus::Closed)?;
    let button_token = smtc.ButtonPressed(&TypedEventHandler::new(
        |_, args: Ref<SystemMediaTransportControlsButtonPressedEventArgs>| {
            if let Some(args) = args.as_ref() {
                let kind = match args.Button()? {
                    SystemMediaTransportControlsButton::Play => EVENT_PLAY,
                    SystemMediaTransportControlsButton::Pause => EVENT_PAUSE,
                    SystemMediaTransportControlsButton::Stop => EVENT_STOP,
                    SystemMediaTransportControlsButton::Next => EVENT_NEXT,
                    SystemMediaTransportControlsButton::Previous => EVENT_PREVIOUS,
                    _ => return Ok(()),
                };
                emit(kind, 0);
            }
            Ok(())
        },
    ))?;
    let seek_token = smtc.PlaybackPositionChangeRequested(&TypedEventHandler::new(
        |_, args: Ref<PlaybackPositionChangeRequestedEventArgs>| {
            if let Some(args) = args.as_ref() {
                emit(EVENT_SEEK, args.RequestedPlaybackPosition()?.Duration / TICKS_PER_MS);
            }
            Ok(())
        },
    ))?;
    Ok(Controls { smtc, window: 0, button_token, seek_token, duration_ms: 0 })
}

// Timeline values are in ticks of 100 nanoseconds.
const TICKS_PER_MS: i64 = 10_000;

fn span(ms: i64) -> TimeSpan {
    TimeSpan { Duration: crate::ticks(ms) }
}

pub fn set_track(track: &Track) -> Result<(), i32> {
    with_controls(|controls| {
        let display = controls.smtc.DisplayUpdater()?;
        display.ClearAll()?;
        display.SetType(MediaPlaybackType::Music)?;
        let music = display.MusicProperties()?;
        music.SetTitle(&HSTRING::from(&track.title))?;
        music.SetArtist(&HSTRING::from(&track.artist))?;
        music.SetAlbumTitle(&HSTRING::from(&track.album))?;
        music.SetAlbumArtist(&HSTRING::from(&track.album_artist))?;
        match &track.art {
            Some(bytes) => display.SetThumbnail(&picture(bytes)?)?,
            None => display.SetThumbnail(None)?,
        }
        display.Update()?;
        controls.duration_ms = track.duration_ms;
        timeline(controls, 0)
    })
}

// The cover as a stream the system can read.
fn picture(bytes: &[u8]) -> windows::core::Result<RandomAccessStreamReference> {
    let stream = InMemoryRandomAccessStream::new()?;
    let writer = DataWriter::CreateDataWriter(&stream)?;
    writer.WriteBytes(bytes)?;
    writer.StoreAsync()?.join()?;
    writer.FlushAsync()?.join()?;
    writer.DetachStream()?;
    stream.Seek(0)?;
    RandomAccessStreamReference::CreateFromStream(&stream)
}

fn timeline(controls: &Controls, position_ms: i64) -> windows::core::Result<()> {
    let line = SystemMediaTransportControlsTimelineProperties::new()?;
    let end = controls.duration_ms.max(0);
    line.SetStartTime(span(0))?;
    line.SetEndTime(span(end))?;
    line.SetMinSeekTime(span(0))?;
    line.SetMaxSeekTime(span(end))?;
    line.SetPosition(span(crate::clamp_position(position_ms, end)))?;
    controls.smtc.UpdateTimelineProperties(&line)
}

pub fn set_playback(
    status: Status,
    position_ms: i64,
    can_previous: bool,
    can_next: bool,
    rate: f64,
) -> Result<(), i32> {
    with_controls(|controls| {
        let smtc = &controls.smtc;
        smtc.SetPlaybackStatus(match status {
            Status::Stopped => MediaPlaybackStatus::Stopped,
            Status::Playing => MediaPlaybackStatus::Playing,
            Status::Paused => MediaPlaybackStatus::Paused,
        })?;
        smtc.SetIsPreviousEnabled(can_previous)?;
        smtc.SetIsNextEnabled(can_next)?;
        // The speed, kept as it was while paused or waiting for sound.
        if rate > 0.0 {
            smtc.SetPlaybackRate(rate)?;
        }
        timeline(controls, position_ms)
    })
}

pub fn clear() -> Result<(), i32> {
    with_controls(|controls| {
        let display = controls.smtc.DisplayUpdater()?;
        display.ClearAll()?;
        display.Update()?;
        controls.duration_ms = 0;
        controls.smtc.SetPlaybackStatus(MediaPlaybackStatus::Closed)
    })
}

pub fn stop() {
    let taken = CONTROLS.lock().unwrap_or_else(|e| e.into_inner()).take();
    if let Some(controls) = taken {
        let _ = controls.smtc.RemoveButtonPressed(controls.button_token);
        let _ = controls.smtc.RemovePlaybackPositionChangeRequested(controls.seek_token);
        let _ = controls.smtc.DisplayUpdater().and_then(|d| {
            d.ClearAll()?;
            d.Update()
        });
        let _ = controls.smtc.SetPlaybackStatus(MediaPlaybackStatus::Closed);
        let _ = controls.smtc.SetIsEnabled(false);
        close_window(controls.window);
    }
}

pub fn describe_sessions() -> Result<String, i32> {
    describe().map_err(code)
}

fn describe() -> windows::core::Result<String> {
    unsafe { CoIncrementMTAUsage() }?;
    let manager = GlobalSystemMediaTransportControlsSessionManager::RequestAsync()?.join()?;
    let sessions = manager.GetSessions()?;
    let mut lines = Vec::new();
    for session in &sessions {
        let app = session.SourceAppUserModelId().map(|s| s.to_string()).unwrap_or_default();
        // An app with nothing to show yet answers "not ready"; it gets a
        // line with just its name.
        let described = (|| -> windows::core::Result<String> {
            let about = session.TryGetMediaPropertiesAsync()?.join()?;
            let status = session.GetPlaybackInfo()?.PlaybackStatus()?;
            let line = session.GetTimelineProperties()?;
            Ok(format!(
                "{}\t{}\t{}\t{}\t{}\t{}\t{}",
                about.Title()?,
                about.Artist()?,
                about.AlbumTitle()?,
                status.0,
                line.Position()?.Duration / TICKS_PER_MS,
                line.EndTime()?.Duration / TICKS_PER_MS,
                if about.Thumbnail().is_ok() { 1 } else { 0 },
            ))
        })();
        lines.push(match described {
            Ok(fields) => format!("{app}\t{fields}"),
            Err(e) => format!("{app}\t(nothing to read: {:#x})", e.code().0),
        });
    }
    Ok(lines.join("\n"))
}

// A window that is never shown, with its own thread to hear messages on.
fn hidden_window() -> Result<isize, i32> {
    let (sender, receiver) = mpsc::channel::<Result<isize, i32>>();
    thread::Builder::new()
        .name("octo-system-window".into())
        .spawn(move || unsafe {
            let made = (|| -> windows::core::Result<HWND> {
                let module = GetModuleHandleW(None)?;
                let class = WNDCLASSW {
                    lpfnWndProc: Some(window_messages),
                    hInstance: module.into(),
                    lpszClassName: w!("OctoSystemWindow"),
                    ..Default::default()
                };
                // A second start after a stop finds the class already there.
                RegisterClassW(&class);
                CreateWindowExW(
                    WINDOW_EX_STYLE(0),
                    w!("OctoSystemWindow"),
                    w!("Octo"),
                    WS_OVERLAPPEDWINDOW,
                    0,
                    0,
                    0,
                    0,
                    None,
                    None,
                    Some(module.into()),
                    None,
                )
            })();
            match made {
                Ok(window) => {
                    let _ = sender.send(Ok(window.0 as isize));
                    // After the window is handed back, so a refusal or a
                    // panic here never holds up the media controls.
                    let _ = catch_unwind(AssertUnwindSafe(|| hear_display_power(window)));
                    let mut message = MSG::default();
                    while GetMessageW(&mut message, None, 0, 0).as_bool() {
                        let _ = TranslateMessage(&message);
                        DispatchMessageW(&message);
                    }
                }
                Err(e) => {
                    let _ = sender.send(Err(code(e)));
                }
            }
        })
        .map_err(|_| crate::PANICKED)?;
    receiver.recv().map_err(|_| crate::PANICKED)?
}

fn close_window(window: isize) {
    if window != 0 {
        unsafe {
            let _ = PostMessageW(Some(HWND(window as *mut _)), WM_CLOSE, WPARAM(0), LPARAM(0));
        }
    }
}

// The console display's power state (GUID_CONSOLE_DISPLAY_STATE).
const CONSOLE_DISPLAY_STATE: GUID = GUID::from_u128(0x6fe69556_704a_47a0_8f24_c28d936fda47);

thread_local! {
    // The console display's power notification for the window on this
    // thread, 0 when there is none.
    static DISPLAY_POWER: Cell<isize> = const { Cell::new(0) };
}

// Asks Windows to tell `window` when the console display goes off, on or
// dim; Windows also sends the state at once. A refusal is ignored: the
// window still serves the media keys and sleep and wake.
fn hear_display_power(window: HWND) {
    hear_display_power_with(window, |recipient| unsafe {
        RegisterPowerSettingNotification(recipient, &CONSOLE_DISPLAY_STATE, DEVICE_NOTIFY_WINDOW_HANDLE)
    });
}

fn hear_display_power_with(
    window: HWND,
    register: impl FnOnce(HANDLE) -> windows::core::Result<HPOWERNOTIFY>,
) {
    if let Ok(handle) = register(HANDLE(window.0)) {
        DISPLAY_POWER.with(|power| power.set(handle.0));
    }
}

// Stops the console display's notification, before the window goes.
fn stop_display_power() {
    let handle = DISPLAY_POWER.with(|power| power.replace(0));
    if handle != 0 {
        let _ = unsafe { UnregisterPowerSettingNotification(HPOWERNOTIFY(handle)) };
    }
}

// The primary display's mode now: width, height, bits per pixel and refresh
// rate. While a change is announced it is already the current one.
fn current_mode() -> Option<(u32, u32, u32, u32)> {
    let mut mode = DEVMODEW { dmSize: size_of::<DEVMODEW>() as u16, ..Default::default() };
    let read = unsafe { EnumDisplaySettingsW(PCWSTR::null(), ENUM_CURRENT_SETTINGS, &mut mode) };
    read.as_bool().then_some((
        mode.dmPelsWidth,
        mode.dmPelsHeight,
        mode.dmBitsPerPel,
        mode.dmDisplayFrequency,
    ))
}

// Tells the app a display changed mode, with the rate, which the message
// itself does not carry (a change of rate alone comes with the same size and
// bits). When the mode cannot be read, the message's size and bits go with
// a rate of 0.
fn display_changed(w: WPARAM, l: LPARAM) {
    let (width, height, bits, hertz) = current_mode().unwrap_or_else(|| {
        let size = l.0 as u32;
        (size & 0xFFFF, (size >> 16) & 0xFFFF, w.0 as u32, 0)
    });
    emit(EVENT_DISPLAY_MODE, display::pack_mode(width, height, bits, hertz));
}

// The console display's power state from a power setting message, when the
// message is about that setting and carries the four bytes it should.
//
// Safety: `l` is 0 or points to a POWERBROADCAST_SETTING as Windows sends
// it, followed by `DataLength` bytes.
unsafe fn power_setting_changed(l: LPARAM) {
    if l.0 == 0 {
        return;
    }
    let setting = l.0 as *const POWERBROADCAST_SETTING;
    let (guid, length) = unsafe {
        (
            std::ptr::read_unaligned(&raw const (*setting).PowerSetting),
            std::ptr::read_unaligned(&raw const (*setting).DataLength),
        )
    };
    let state = display::power_state(guid == CONSOLE_DISPLAY_STATE, length, || unsafe {
        let data = setting.cast::<u8>().add(std::mem::offset_of!(POWERBROADCAST_SETTING, Data));
        std::ptr::read_unaligned(data.cast::<u32>())
    });
    if let Some(state) = state {
        emit(EVENT_DISPLAY_STATE, state);
    }
}

unsafe extern "system" fn window_messages(window: HWND, message: u32, w: WPARAM, l: LPARAM) -> LRESULT {
    // A panic must not unwind into Windows, which would end the app: a
    // message whose handling panics goes to the default handler instead.
    catch_unwind(AssertUnwindSafe(|| unsafe { handle_message(window, message, w, l) }))
        .unwrap_or_else(|_| unsafe { DefWindowProcW(window, message, w, l) })
}

unsafe fn handle_message(window: HWND, message: u32, w: WPARAM, l: LPARAM) -> LRESULT {
    match message {
        WM_POWERBROADCAST => {
            match w.0 as u32 {
                PBT_APMSUSPEND => emit(EVENT_SLEEP, 0),
                PBT_APMRESUMEAUTOMATIC => emit(EVENT_WAKE, 0),
                PBT_POWERSETTINGCHANGE => unsafe { power_setting_changed(l) },
                _ => {}
            }
            LRESULT(1)
        }
        WM_DISPLAYCHANGE => {
            display_changed(w, l);
            unsafe { DefWindowProcW(window, message, w, l) }
        }
        WM_CLOSE => {
            stop_display_power();
            unsafe {
                let _ = DestroyWindow(window);
            }
            LRESULT(0)
        }
        WM_DESTROY => {
            stop_display_power();
            unsafe { PostQuitMessage(0) };
            LRESULT(0)
        }
        _ => unsafe { DefWindowProcW(window, message, w, l) },
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::thread::ThreadId;
    use windows::Win32::UI::WindowsAndMessaging::SendMessageW;
    use windows::core::HRESULT;

    // What the library told the app, and on which thread.
    static HEARD: Mutex<Vec<(i32, i64, ThreadId)>> = Mutex::new(Vec::new());

    extern "C" fn record(kind: i32, value: i64) {
        HEARD.lock().unwrap_or_else(|e| e.into_inner()).push((kind, value, thread::current().id()));
    }

    // What was told on this thread since the last look, taken out of the
    // record.
    fn told_here() -> Vec<(i32, i64)> {
        let me = thread::current().id();
        let mut heard = HEARD.lock().unwrap_or_else(|e| e.into_inner());
        let here = heard.iter().filter(|h| h.2 == me).map(|h| (h.0, h.1)).collect();
        heard.retain(|h| h.2 != me);
        here
    }

    // A power setting message as Windows lays it out: the setting's GUID, the
    // length of its data, then the data.
    #[repr(C)]
    struct Setting {
        guid: GUID,
        length: u32,
        data: [u8; 8],
    }

    // Hands the window procedure a power setting message on this thread and
    // answers what it told the app.
    fn power_message(window: HWND, guid: GUID, length: u32, value: u32) -> Vec<(i32, i64)> {
        let mut data = [0u8; 8];
        data[..4].copy_from_slice(&value.to_le_bytes());
        let setting = Setting { guid, length, data };
        let message = LPARAM((&raw const setting) as isize);
        let answer = unsafe {
            window_messages(window, WM_POWERBROADCAST, WPARAM(PBT_POWERSETTINGCHANGE as usize), message)
        };
        assert_eq!(answer, LRESULT(1));
        told_here()
    }

    #[test]
    fn the_hidden_window_hears_displays_and_survives_bad_messages() {
        *crate::CALLBACK.lock().unwrap_or_else(|e| e.into_inner()) = Some(record as crate::EventCallback);
        let window = hidden_window().expect("the hidden window");
        let hwnd = HWND(window as *mut _);

        // A real message to the window: its own thread reads the mode, rate
        // included.
        let expected = current_mode().unwrap_or((1234, 567, 32, 0));
        let _ = unsafe {
            SendMessageW(hwnd, WM_DISPLAYCHANGE, Some(WPARAM(32)), Some(LPARAM((567 << 16) | 1234)))
        };
        let modes: Vec<i64> = HEARD
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .iter()
            .filter(|h| h.0 == EVENT_DISPLAY_MODE)
            .map(|h| h.1)
            .collect();
        assert_eq!(modes, vec![display::pack_mode(expected.0, expected.1, expected.2, expected.3)]);

        // The console display's state, and messages that must say nothing.
        assert_eq!(power_message(hwnd, CONSOLE_DISPLAY_STATE, 4, 2), vec![(EVENT_DISPLAY_STATE, 2)]);
        assert_eq!(power_message(hwnd, CONSOLE_DISPLAY_STATE, 4, 0), vec![(EVENT_DISPLAY_STATE, 0)]);
        assert!(power_message(hwnd, GUID::from_u128(1), 4, 1).is_empty(), "another setting");
        assert!(power_message(hwnd, CONSOLE_DISPLAY_STATE, 2, 1).is_empty(), "a short setting");
        assert!(power_message(hwnd, CONSOLE_DISPLAY_STATE, 4, 9).is_empty(), "an unknown state");
        let empty = unsafe {
            window_messages(hwnd, WM_POWERBROADCAST, WPARAM(PBT_POWERSETTINGCHANGE as usize), LPARAM(0))
        };
        assert_eq!(empty, LRESULT(1));
        assert!(told_here().is_empty(), "no setting at all");

        // A refused registration leaves sleep and wake working.
        hear_display_power_with(hwnd, |_| {
            Err(windows::core::Error::from_hresult(HRESULT(0x8000_4005_u32 as i32)))
        });
        assert_eq!(DISPLAY_POWER.with(Cell::get), 0);
        let _ =
            unsafe { window_messages(hwnd, WM_POWERBROADCAST, WPARAM(PBT_APMSUSPEND as usize), LPARAM(0)) };
        let _ = unsafe {
            window_messages(hwnd, WM_POWERBROADCAST, WPARAM(PBT_APMRESUMEAUTOMATIC as usize), LPARAM(0))
        };
        assert_eq!(told_here(), vec![(EVENT_SLEEP, 0), (EVENT_WAKE, 0)]);

        close_window(window);
        *crate::CALLBACK.lock().unwrap_or_else(|e| e.into_inner()) = None;
    }
}
