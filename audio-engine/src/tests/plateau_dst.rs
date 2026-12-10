use std::io::{self, Read, Write};
use std::net::{Shutdown, TcpListener, TcpStream};
use std::sync::atomic::{AtomicBool, AtomicI64, Ordering};
use std::sync::{Arc, Mutex, MutexGuard};
use std::thread::{self, JoinHandle};
use std::time::{Duration, Instant};

use crate::api::{Engine, QueueItem};
use crate::automix::{SongProfile, SongProfileSection, SongProfileTempo};
use crate::live::engine_counters;
use crate::output::null::NullDriver;
use crate::player::PROFILES_KEPT;
use crate::process_stats::{ProcessStats, process_stats};
use crate::scout::{ScoutJob, SectionPart};
use crate::source::http::{HttpOptions, HttpSource, TitleSlot};
use crate::source::icy::MAX_ICY_TITLES;
use crate::testing::fixtures::{sine, temp_dir, write_wav};
use crate::testing::http_server::{Behaviour, TestServer};

const RATE: u32 = 48_000;
const FOUR_MIB: u64 = 4 << 20;

static DST_SERIAL: Mutex<()> = Mutex::new(());

fn lock_dst() -> MutexGuard<'static, ()> {
    DST_SERIAL.lock().unwrap_or_else(|e| e.into_inner())
}

struct SplitMix64(u64);

impl SplitMix64 {
    fn next_u64(&mut self) -> u64 {
        self.0 = self.0.wrapping_add(0x9e37_79b9_7f4a_7c15);
        let mut z = self.0;
        z = (z ^ (z >> 30)).wrapping_mul(0xbf58_476d_1ce4_e5b9);
        z = (z ^ (z >> 27)).wrapping_mul(0x94d0_49bb_1331_11eb);
        z ^ (z >> 31)
    }

    fn next_usize(&mut self, bound: usize) -> usize {
        (self.next_u64() as usize) % bound
    }
}

fn queue_item(id: String, source: String) -> QueueItem {
    QueueItem {
        id,
        source,
        album_id: None,
        album_order: None,
        duration_ms: Some(180_000),
        replay_gain: None,
        headers: Vec::new(),
        secure_headers: Vec::new(),
        genre: None,
        bpm: Some(120.0),
        live: false,
        hls: false,
    }
}

fn synthetic_profile(seed: u64) -> SongProfile {
    let level = -14.0f32 - (seed % 8) as f32;
    let section = |start_ms: i64| SongProfileSection {
        start_ms,
        hop_ms: 100,
        levels: vec![level; 64],
        body_db: f64::from(level),
        gate_db: f64::from(level) - 24.0,
        sound_start_ms: Some(start_ms),
        sound_end_ms: Some(start_ms + 6_400),
        outro_start_ms: None,
        intro_end_ms: None,
        boundaries_ms: vec![start_ms, start_ms + 3_200],
        tempo: Some(SongProfileTempo {
            bpm: 120.0 + (seed % 20) as f64,
            beat_ms: 500.0,
            first_beat_ms: 0.0,
            downbeat_ms: 0.0,
            confidence: 0.9,
            consistency: 0.9,
            steady: true,
        }),
    };
    SongProfile {
        duration_ms: 180_000,
        body_db: Some(f64::from(level)),
        tempo: None,
        head: section(0),
        tail: section(173_600),
        revision: 2,
    }
}

fn trim_allocator() {
    #[cfg(all(target_os = "linux", target_env = "gnu"))]
    {
        unsafe extern "C" {
            fn malloc_trim(pad: usize) -> i32;
        }
        unsafe {
            let _ = malloc_trim(0);
        }
    }
}

fn settled_stats() -> ProcessStats {
    thread::sleep(Duration::from_millis(80));
    trim_allocator();
    let mut prev = process_stats();
    for _ in 0..20 {
        thread::sleep(Duration::from_millis(20));
        trim_allocator();
        let now = process_stats();
        if now.threads == prev.threads && now.handles == prev.handles {
            return now;
        }
        prev = now;
    }
    prev
}

fn wait_for_zero_counters(local_streams: Option<&AtomicI64>) {
    let deadline = Instant::now() + Duration::from_secs(5);
    loop {
        let global = engine_counters();
        let local_ok = local_streams.is_none_or(|c| c.load(Ordering::Relaxed) == 0);
        if local_ok && global.http_streams == 0 && global.hls_streams == 0 && global.loop_videos == 0 {
            return;
        }
        assert!(
            Instant::now() < deadline,
            "engine counters did not return to zero: global={global:?} local={:?}",
            local_streams.map(|c| c.load(Ordering::Relaxed))
        );
        thread::sleep(Duration::from_millis(20));
    }
}

fn assert_plateau_live(label: &str, warmup: &ProcessStats) {
    let deadline = Instant::now() + Duration::from_secs(4);
    loop {
        let end = settled_stats();
        let rss_delta = warmup
            .working_set
            .zip(end.working_set)
            .map(|(w, e)| e.saturating_sub(w));
        let priv_delta = warmup
            .private_bytes
            .zip(end.private_bytes)
            .map(|(w, e)| e.saturating_sub(w));
        let thr_delta = warmup.threads.zip(end.threads).map(|(w, e)| e.saturating_sub(w));
        let fd_delta = warmup.handles.zip(end.handles).map(|(w, e)| e.saturating_sub(w));

        #[cfg(any(target_os = "linux", windows))]
        assert!(
            rss_delta.is_some() && priv_delta.is_some() && thr_delta.is_some() && fd_delta.is_some(),
            "{label}: process stats unavailable (warmup={warmup:?}, end={end:?})"
        );

        let rss_ok = rss_delta.is_none_or(|d| d <= FOUR_MIB);
        let priv_ok = priv_delta.is_none_or(|d| d <= FOUR_MIB);
        let thr_ok = thr_delta.is_none_or(|d| d <= 2);
        let fd_ok = fd_delta.is_none_or(|d| d <= 4);

        if rss_ok && priv_ok && thr_ok && fd_ok {
            println!(
                "DST_PLATEAU {label}: rss_delta={rss_delta:?}B priv_delta={priv_delta:?}B threads_delta={thr_delta:?} fd_delta={fd_delta:?}"
            );
            return;
        }
        if Instant::now() >= deadline {
            assert!(
                rss_ok,
                "{label}: VmRSS grew by {:?} bytes (warmup={:?}, end={:?}, limit={FOUR_MIB})",
                rss_delta, warmup.working_set, end.working_set
            );
            assert!(
                priv_ok,
                "{label}: private_bytes grew by {:?} bytes (warmup={:?}, end={:?}, limit={FOUR_MIB})",
                priv_delta, warmup.private_bytes, end.private_bytes
            );
            assert!(
                thr_ok,
                "{label}: threads grew by {:?} (warmup={:?}, end={:?})",
                thr_delta, warmup.threads, end.threads
            );
            assert!(
                fd_ok,
                "{label}: open FDs grew by {:?} (warmup={:?}, end={:?})",
                fd_delta, warmup.handles, end.handles
            );
        }
        thread::sleep(Duration::from_millis(50));
    }
}

fn assert_resources_reclaimed_live(label: &str, baseline: &ProcessStats) {
    let deadline = Instant::now() + Duration::from_secs(4);
    loop {
        let after = settled_stats();
        let thr_delta = baseline.threads.zip(after.threads).map(|(b, a)| a.saturating_sub(b));
        let fd_delta = baseline.handles.zip(after.handles).map(|(b, a)| a.saturating_sub(b));
        #[cfg(any(target_os = "linux", windows))]
        assert!(
            thr_delta.is_some() && fd_delta.is_some(),
            "{label}: thread/FD stats unavailable (baseline={baseline:?}, after={after:?})"
        );
        let thr_ok = thr_delta.is_none_or(|d| d <= 2);
        let fd_ok = fd_delta.is_none_or(|d| d <= 4);
        if thr_ok && fd_ok {
            println!("DST_RECLAIM {label}: threads_delta={thr_delta:?} fd_delta={fd_delta:?}");
            return;
        }
        if Instant::now() >= deadline {
            assert!(
                thr_ok,
                "{label}: threads grew by {:?} (baseline={:?}, after={:?})",
                thr_delta, baseline.threads, after.threads
            );
            assert!(
                fd_ok,
                "{label}: open FDs grew by {:?} (baseline={:?}, after={:?})",
                fd_delta, baseline.handles, after.handles
            );
        }
        thread::sleep(Duration::from_millis(50));
    }
}

struct CleanTcpServer {
    port: u16,
    stop: Arc<AtomicBool>,
    handle: Option<JoinHandle<()>>,
}

impl CleanTcpServer {
    fn start(handler: impl Fn(TcpStream, Arc<AtomicBool>) + Send + Sync + 'static) -> Self {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        listener.set_nonblocking(true).unwrap();
        let port = listener.local_addr().unwrap().port();
        let stop = Arc::new(AtomicBool::new(false));
        let stop_bg = stop.clone();
        let handler = Arc::new(handler);
        let handle = thread::Builder::new()
            .name("dst-server".into())
            .spawn(move || {
                let mut workers: Vec<JoinHandle<()>> = Vec::new();
                let reap_finished = |workers: &mut Vec<JoinHandle<()>>| {
                    let mut kept = Vec::new();
                    for w in workers.drain(..) {
                        if w.is_finished() {
                            let _ = w.join();
                        } else {
                            kept.push(w);
                        }
                    }
                    *workers = kept;
                };
                while !stop_bg.load(Ordering::Acquire) {
                    match listener.accept() {
                        Ok((stream, _)) => {
                            let h = handler.clone();
                            let s = stop_bg.clone();
                            if let Ok(worker) = thread::Builder::new()
                                .name("dst-conn".into())
                                .spawn(move || h(stream, s))
                            {
                                workers.push(worker);
                            }
                            if workers.len() > 32 {
                                reap_finished(&mut workers);
                            }
                        }
                        Err(e) if e.kind() == io::ErrorKind::WouldBlock => {
                            if !workers.is_empty() {
                                reap_finished(&mut workers);
                            }
                            thread::sleep(Duration::from_millis(5));
                        }
                        Err(_) => break,
                    }
                }
                for w in workers {
                    let _ = w.join();
                }
            })
            .unwrap();
        Self { port, stop, handle: Some(handle) }
    }

    fn url(&self, path: &str) -> String {
        format!("http://127.0.0.1:{}{path}", self.port)
    }

    fn shutdown(mut self) {
        self.stop.store(true, Ordering::Release);
        if let Some(handle) = self.handle.take() {
            let _ = handle.join();
        }
    }
}

impl Drop for CleanTcpServer {
    fn drop(&mut self) {
        self.stop.store(true, Ordering::Release);
        if let Some(handle) = self.handle.take() {
            let _ = handle.join();
        }
    }
}

#[test]
fn player_10k_op_storm_bounds_profiles_and_plateaus_memory() {
    let _serial = lock_dst();
    let dir = temp_dir();
    let mut local_sources = Vec::new();
    for i in 0..4 {
        let path = dir.join(format!("tone_{i}.wav"));
        write_wav(&path, RATE, 2, &sine(220.0 + i as f64 * 110.0, RATE, 2, 0, RATE as usize / 2, 0.25));
        local_sources.push(path.to_string_lossy().to_string());
    }
    let wav_bytes = std::fs::read(&local_sources[0]).unwrap();
    let http_server = TestServer::start(wav_bytes, Behaviour { content_type: "audio/wav", ..Default::default() });
    let remote_url = http_server.url();

    let queue_len = 2_000usize;
    let base_queue: Vec<QueueItem> = (0..queue_len)
        .map(|i| {
            let source = if i.is_multiple_of(64) {
                remote_url.clone()
            } else {
                local_sources[i % local_sources.len()].clone()
            };
            queue_item(format!("track-{i}"), source)
        })
        .collect();

    let engine = Engine::with_driver(Box::new(|| Box::new(NullDriver::new(RATE, 2).at_speed(4.0))));
    engine.load(base_queue.clone(), 0, 0, true).unwrap();
    let _ = engine.devices();

    let mut rng = SplitMix64(0x5EED_6A10_1000_0001);
    let mut warmup_stats = None;
    let total_ops = 10_000usize;
    let warmup_ops = 2_000usize;

    for op in 1..=total_ops {
        let roll = rng.next_usize(100);
        match roll {
            0..45 => {
                let idx = rng.next_usize(queue_len);
                let profile = if roll < 38 { Some(synthetic_profile(op as u64)) } else { None };
                engine.set_song_profile(format!("track-{idx}"), profile).unwrap();
            }
            45..65 => {
                let idx = rng.next_usize(queue_len) as u32;
                engine.skip_to(idx).unwrap();
            }
            65..75 => {
                engine.skip_next().unwrap();
            }
            75..88 => {
                let ms = (rng.next_u64() % 400) + 10;
                engine.seek(ms).unwrap();
            }
            88..94 => {
                if roll.is_multiple_of(2) {
                    engine.pause().unwrap();
                } else {
                    engine.play().unwrap();
                }
            }
            94..98 => {
                let offset = rng.next_usize(128);
                let mut rotated = Vec::with_capacity(queue_len);
                rotated.extend_from_slice(&base_queue[offset..]);
                rotated.extend_from_slice(&base_queue[..offset]);
                let cur = rng.next_usize(queue_len) as u32;
                engine.replace_queue(rotated, cur).unwrap();
            }
            _ => {
                let start = rng.next_usize(queue_len - 32);
                engine.replace_upcoming(base_queue[start..start + 32].to_vec()).unwrap();
            }
        }
        if op.is_multiple_of(250) {
            let _ = engine.devices();
            let kept = engine.profiles_len();
            assert!(kept <= PROFILES_KEPT, "profiles exceeded cap at op {op}: {kept} > {PROFILES_KEPT}");
        }
        if op == warmup_ops {
            let _ = engine.devices();
            warmup_stats = Some(settled_stats());
        }
    }

    let _ = engine.devices();
    let final_kept = engine.profiles_len();
    assert!(final_kept <= PROFILES_KEPT, "profiles exceeded cap at end: {final_kept} > {PROFILES_KEPT}");
    let warmup = warmup_stats.expect("warmup snapshot recorded");
    assert_plateau_live("player_10k_op_storm", &warmup);

    engine.load(Vec::new(), 0, 0, false).unwrap();
    let _ = engine.devices();
    assert_eq!(engine.profiles_len(), 0, "Clear must empty Player.profiles");

    engine.shutdown();
    wait_for_zero_counters(None);
    drop(http_server);
}

#[test]
fn rapid_skip_storm_against_stalled_tcp_exits_promptly_and_reclaims_resources() {
    let _serial = lock_dst();
    wait_for_zero_counters(None);

    let server = CleanTcpServer::start(|mut stream, stop| {
        let _ = stream.set_read_timeout(Some(Duration::from_millis(25)));
        let mut buf = [0u8; 256];
        while !stop.load(Ordering::Acquire) {
            match stream.read(&mut buf) {
                Ok(0) => break,
                Ok(_) => {}
                Err(e) if matches!(e.kind(), io::ErrorKind::WouldBlock | io::ErrorKind::TimedOut) => {}
                Err(_) => break,
            }
        }
        let _ = stream.shutdown(Shutdown::Both);
    });
    let baseline = settled_stats();

    let queue: Vec<QueueItem> = (0..64)
        .map(|i| queue_item(format!("stalled-{i}"), server.url(&format!("/track/{i}.flac"))))
        .collect();

    let engine = Engine::with_driver(Box::new(|| Box::new(NullDriver::new(RATE, 2))));
    engine.load(queue.clone(), 0, 0, true).unwrap();
    for i in 1..16u32 {
        engine.skip_to(i).unwrap();
    }
    let mut warm_scouts = Vec::new();
    for i in 0..16 {
        warm_scouts.push(ScoutJob::start(
            server.url(&format!("/warm-scout/{i}.flac")),
            HttpOptions::default(),
            SectionPart::Head { secs: 2.0 },
            None,
        ));
    }
    let _ = engine.devices();
    thread::sleep(Duration::from_millis(30));
    drop(warm_scouts);
    let warmup = settled_stats();

    let started = Instant::now();
    for i in 16..64u32 {
        engine.skip_to(i).unwrap();
        if i.is_multiple_of(8) {
            let _ = engine.devices();
            thread::sleep(Duration::from_millis(10));
        }
    }
    let _ = engine.devices();

    let mut scouts = Vec::new();
    for i in 0..16 {
        scouts.push(ScoutJob::start(
            server.url(&format!("/scout/{i}.flac")),
            HttpOptions::default(),
            SectionPart::Head { secs: 2.0 },
            None,
        ));
    }
    thread::sleep(Duration::from_millis(30));
    drop(scouts);

    engine.load(Vec::new(), 0, 0, false).unwrap();
    let _ = engine.devices();
    engine.shutdown();

    let elapsed = started.elapsed();
    assert!(
        elapsed < Duration::from_secs(4),
        "rapid skip storm against stalled host took too long: {elapsed:?}"
    );

    wait_for_zero_counters(None);
    assert_plateau_live("stalled_tcp_rapid_skip_storm", &warmup);
    assert_resources_reclaimed_live("stalled_tcp_rapid_skip_storm", &baseline);
    server.shutdown();
}

#[cfg(target_os = "linux")]
#[test]
fn cancelled_in_progress_tcp_connect_aborts_within_milliseconds() {
    use crate::source::http::cancel;
    let _serial = lock_dst();
    use std::os::fd::{AsRawFd, FromRawFd, OwnedFd};

    const AF_INET: i32 = 2;
    const SOCK_STREAM: i32 = 1;
    const SOCK_CLOEXEC: i32 = 0o2000000;

    #[repr(C)]
    struct SockAddrIn {
        sin_family: u16,
        sin_port: u16,
        sin_addr: u32,
        sin_zero: [u8; 8],
    }

    unsafe extern "C" {
        fn socket(domain: i32, ty: i32, protocol: i32) -> i32;
        fn bind(fd: i32, addr: *const u8, len: u32) -> i32;
        fn listen(fd: i32, backlog: i32) -> i32;
        fn getsockname(fd: i32, addr: *mut u8, len: *mut u32) -> i32;
    }

    let raw_fd = unsafe { socket(AF_INET, SOCK_STREAM | SOCK_CLOEXEC, 0) };
    assert!(raw_fd >= 0);
    let listener = unsafe { OwnedFd::from_raw_fd(raw_fd) };
    let mut sa = SockAddrIn {
        sin_family: AF_INET as u16,
        sin_port: 0,
        sin_addr: u32::from_ne_bytes([127, 0, 0, 1]),
        sin_zero: [0; 8],
    };
    let mut len = std::mem::size_of::<SockAddrIn>() as u32;
    assert_eq!(unsafe { bind(listener.as_raw_fd(), (&raw const sa).cast::<u8>(), len) }, 0);
    assert_eq!(unsafe { listen(listener.as_raw_fd(), 1) }, 0);
    assert_eq!(unsafe { getsockname(listener.as_raw_fd(), (&raw mut sa).cast::<u8>(), &raw mut len) }, 0);
    let port = u16::from_be(sa.sin_port);

    let mut fillers = Vec::new();
    for _ in 0..8 {
        match TcpStream::connect_timeout(&format!("127.0.0.1:{port}").parse().unwrap(), Duration::from_millis(50)) {
            Ok(s) => fillers.push(s),
            Err(_) => break,
        }
    }
    assert!(fillers.len() < 8, "listen backlog did not saturate (fillers={})", fillers.len());

    let flag = Arc::new(AtomicBool::new(false));
    let opts = HttpOptions { cancel: Some(flag.clone()), ..Default::default() };
    let url = format!("http://127.0.0.1:{port}/blocked");
    let started = Instant::now();
    let opener = thread::spawn(move || HttpSource::open(&url, opts));
    thread::sleep(Duration::from_millis(60));
    assert!(!opener.is_finished(), "connect must still be blocked before cancel");
    cancel(&flag);
    let outcome = opener.join().unwrap();
    let elapsed = started.elapsed();

    drop(fillers);
    drop(listener);
    let err = outcome.err().expect("cancelled open must fail");
    assert!(
        err.to_string().contains("cancelled"),
        "cancelled open must report cancelled error, got: {err:?}"
    );
    assert!(
        elapsed < Duration::from_millis(600),
        "cancelled TCP connect hung for {elapsed:?}"
    );
}

#[test]
fn adversarial_icy_metaint_16_bounds_title_queue_and_plateaus_rss() {
    let _serial = lock_dst();
    wait_for_zero_counters(None);
    let baseline = settled_stats();

    let total_blocks = 10_000usize;
    let warmup_blocks = 2_000usize;
    let metaint = 16usize;
    let server = CleanTcpServer::start(move |mut stream, stop| {
        let _ = stream.set_read_timeout(Some(Duration::from_millis(200)));
        let mut req = [0u8; 512];
        let _ = stream.read(&mut req);
        let header = format!(
            "HTTP/1.1 200 OK\r\nContent-Type: audio/mpeg\r\nicy-metaint: {metaint}\r\nConnection: close\r\n\r\n"
        );
        if stream.write_all(header.as_bytes()).is_err() {
            return;
        }
        let audio = [0xAAu8; 16];
        let mut payload = Vec::with_capacity(256);
        for i in 0..total_blocks {
            if stop.load(Ordering::Acquire) {
                return;
            }
            payload.clear();
            payload.extend_from_slice(&audio);
            let meta = format!("StreamTitle='Adversarial FM - Song {i}';StreamUrl='https://img.test/{i}.jpg';");
            let mut block = meta.into_bytes();
            block.resize(block.len().div_ceil(16) * 16, 0);
            payload.push((block.len() / 16) as u8);
            payload.extend_from_slice(&block);
            if stream.write_all(&payload).is_err() {
                return;
            }
        }
        let _ = stream.flush();
        let _ = stream.shutdown(Shutdown::Both);
    });

    static LOCAL_HTTP: AtomicI64 = AtomicI64::new(0);
    let slot = Arc::new(TitleSlot::default());
    let opts = HttpOptions {
        live: true,
        read_ahead: 4 << 20,
        keep_behind: 64 << 10,
        live_backoff: Duration::from_millis(10),
        titles: Some(slot.clone()),
        stream_count: &LOCAL_HTTP,
        ..Default::default()
    };
    let mut source = HttpSource::open(&server.url("/icy"), opts).unwrap();

    thread::sleep(Duration::from_millis(120));
    let queued_ahead = source.pending_titles_len();
    assert!(
        queued_ahead <= MAX_ICY_TITLES,
        "ICY title queue exceeded hard cap during read-ahead burst: {queued_ahead} > {MAX_ICY_TITLES}"
    );

    let mut buf = [0u8; 256];
    let mut read_bytes = 0usize;
    let target_bytes = total_blocks * metaint;
    let warmup_bytes = warmup_blocks * metaint;
    let mut warmup_stats = None;
    let mut seen_titles = 0usize;

    while read_bytes < target_bytes {
        let want = (target_bytes - read_bytes).min(buf.len());
        let n = source.read(&mut buf[..want]).unwrap();
        assert!(n > 0, "unexpected EOF at {read_bytes}/{target_bytes}");
        read_bytes += n;
        let queued = source.pending_titles_len();
        assert!(queued <= MAX_ICY_TITLES, "ICY title queue grew past cap: {queued} > {MAX_ICY_TITLES}");
        if slot.take().is_some() {
            seen_titles += 1;
        }
        if warmup_stats.is_none() && read_bytes >= warmup_bytes {
            warmup_stats = Some(settled_stats());
        }
    }

    assert!(seen_titles > 0, "live reader should surface at least one ICY title");
    let warmup = warmup_stats.expect("warmup snapshot recorded");
    assert_plateau_live("adversarial_icy_metaint_16_rss", &warmup);
    drop(source);
    server.shutdown();

    wait_for_zero_counters(Some(&LOCAL_HTTP));
    assert_resources_reclaimed_live("adversarial_icy_metaint_16_cleanup", &baseline);
}
