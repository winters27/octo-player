//! A song streamed over HTTP(S), read like a file.
//!
//! A background thread fetches ahead of the reader into a window of memory.
//! Seeking inside the window is free; further away it asks the server for a
//! range, or, for a server that ignores ranges, fetches from the start again
//! and skips. A dropped connection is picked up where it broke off, and a
//! connection that goes quiet for too long is replaced.
//!
//! A live stream (live radio) has no length and no ranges: it is never
//! sought, a new connection carries on from wherever the server is now, and
//! its in-stream titles are taken out of the audio.

use std::cell::RefCell;
use std::collections::VecDeque;
use std::fmt;
use std::io::{self, Read, Seek, SeekFrom, Write};
use std::net::{Shutdown, SocketAddr, TcpStream};
use std::sync::atomic::{AtomicBool, AtomicI64, AtomicU64, Ordering};
use std::sync::{Arc, Condvar, Mutex, MutexGuard, OnceLock};
use std::thread;
use std::time::{Duration, Instant};

use symphonia::core::io::MediaSource;

use crate::error::{ErrorKind, Failure};
use crate::live::Live;
use crate::source::hls;
use crate::source::icy::{IcySplitter, IcyStatus, MAX_ICY_TITLES, StreamMeta};
use crate::source::trust::{PinnedTls, Trust};
use ureq::unversioned::transport::{
    Buffers, ConnectionDetails, Connector, Either, LazyBuffers, NextTimeout, Transport,
};

/// How a stream is fetched.
#[derive(Clone)]
pub struct HttpOptions {
    /// The client that fetches, with the certificates the engine trusts.
    pub agent: ureq::Agent,
    /// With no new bytes for this long while the reader waits, the
    /// connection is dropped and made again.
    pub stall_timeout: Duration,
    /// How far ahead of the reader to fetch.
    pub read_ahead: usize,
    /// How much already read to keep, for small jumps back.
    pub keep_behind: usize,
    /// Attempts in a row before giving up on a stream.
    pub max_retries: u32,
    /// Extra request headers, such as a server's own. They go only to the
    /// origin (scheme, host and port) of the address opened, or to the same
    /// host over https when that address is http, never to another one a
    /// redirect names, and never show in `Debug`.
    pub headers: Vec<(String, String)>,
    /// More request headers, such as a gateway's sign-in, sent on top of
    /// `headers` but only over https to the same server: never over plain
    /// http, the address opened included, never to another server, and
    /// never shown in `Debug`.
    pub secure_headers: Vec<(String, String)>,
    /// Set while the reader is waiting on the network.
    pub starved: Option<Arc<AtomicBool>>,
    /// Set by the owner to make a waiting read give up at once.
    pub cancel: Option<Arc<AtomicBool>>,
    /// A live stream: no length, never sought, and each new connection
    /// asks for no range and carries on from wherever the server is.
    pub live: bool,
    /// The first wait before connecting to an ended live stream again. It
    /// doubles each time, four times, before the stream counts as gone.
    pub live_backoff: Duration,
    /// A stream made on the way (asked for with a `format` other than `raw`),
    /// which the deck seeks by opening it again at a time. A break, a stall,
    /// an answer other than 2xx to a later request, or a later answer of
    /// another type ends it with a failure to reopen, never another request
    /// for its bytes.
    pub by_time: bool,
    /// How long the deck waits before opening a stream sought by time again
    /// after its server answered busy.
    pub reopen_wait: Duration,
    /// Where a live stream's titles go once the reader reaches them.
    pub titles: Option<Arc<TitleSlot>>,
    /// The address is an HLS playlist, whatever it looks like.
    pub hls: bool,
    /// Counts the streams open on these options until their last fetch
    /// thread lets go.
    pub stream_count: &'static AtomicI64,
    /// The same for HLS streams.
    pub hls_count: &'static AtomicI64,
}

impl Default for HttpOptions {
    fn default() -> Self {
        Self {
            agent: untrusting_agent().clone(),
            stall_timeout: Duration::from_secs(20),
            read_ahead: 4 << 20,
            keep_behind: 1 << 20,
            max_retries: 6,
            headers: Vec::new(),
            secure_headers: Vec::new(),
            starved: None,
            cancel: None,
            live: false,
            live_backoff: Duration::from_secs(1),
            by_time: false,
            reopen_wait: Duration::from_secs(1),
            titles: None,
            hls: false,
            stream_count: &crate::live::HTTP_STREAMS,
            hls_count: &crate::live::HLS_STREAMS,
        }
    }
}

// By hand, so header values, which can be passwords, never reach a log:
// only their names show.
impl fmt::Debug for HttpOptions {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        let names: Vec<&str> = self.headers.iter().map(|(name, _)| name.as_str()).collect();
        let secure: Vec<&str> = self.secure_headers.iter().map(|(name, _)| name.as_str()).collect();
        f.debug_struct("HttpOptions")
            .field("stall_timeout", &self.stall_timeout)
            .field("read_ahead", &self.read_ahead)
            .field("keep_behind", &self.keep_behind)
            .field("max_retries", &self.max_retries)
            .field("headers", &names)
            .field("secure_headers", &secure)
            .field("live", &self.live)
            .field("live_backoff", &self.live_backoff)
            .field("hls", &self.hls)
            .field("by_time", &self.by_time)
            .field("reopen_wait", &self.reopen_wait)
            .finish_non_exhaustive()
    }
}

/// The newest title a live stream reached, until it is picked up.
#[derive(Debug, Default)]
pub struct TitleSlot(Mutex<Option<StreamMeta>>);

impl TitleSlot {
    pub fn put(&self, title: StreamMeta) {
        *self.0.lock().unwrap_or_else(|e| e.into_inner()) = Some(title);
    }

    pub fn take(&self) -> Option<StreamMeta> {
        self.0.lock().unwrap_or_else(|e| e.into_inner()).take()
    }
}

// A jump forward further than this past what is fetched asks the server
// for a range instead of reading through.
const RANGE_JUMP: u64 = 512 << 10;

const CHUNK: usize = 64 << 10;

// Connections in a row to an ended live stream before it counts as gone.
const LIVE_RETRIES: u32 = 4;

// A live connection counts as working, so the count of failures in a row
// starts again, only once it has given this much or lasted this long: a
// server that sends a little and hangs up each time is gone all the same.
const LIVE_GOOD_BYTES: u64 = 64 << 10;
const LIVE_GOOD_TIME: Duration = Duration::from_secs(10);

// The most one read of a live stream gives, so the decoder's read-ahead
// stays short and a title is reached close to when its sound is decoded.
const LIVE_READ: usize = 4 << 10;

/// A client for streams, trusting what the system trusts and the
/// certificates pinned in `trust`. One per engine, shared by every stream,
/// so connections are reused.
pub fn agent(trust: Arc<Trust>) -> ureq::Agent {
    agent_with_idle_limit(trust, IDLE_LIMIT)
}

/// A client whose reads give up after `idle` with nothing arriving.
fn agent_with_idle_limit(trust: Arc<Trust>, idle: Duration) -> ureq::Agent {
    agent_with_parts(trust, idle, ureq::unversioned::resolver::DefaultResolver::default())
}

/// The same, finding where each host is with `resolver`.
fn agent_with_parts(
    trust: Arc<Trust>,
    idle: Duration,
    resolver: impl ureq::unversioned::resolver::Resolver,
) -> ureq::Agent {
    use ureq::unversioned::transport::{ConnectProxyConnector, Connector};
    let config = ureq::Agent::config_builder()
        .http_status_as_error(false)
        // A redirect comes back as an answer: `follow` takes each hop, and
        // decides what it is sent with.
        .max_redirects(0)
        .timeout_connect(Some(Duration::from_secs(10)))
        .timeout_send_request(Some(Duration::from_secs(10)))
        .timeout_recv_response(Some(Duration::from_secs(15)))
        .user_agent("Octo")
        .build();
    // ureq's usual chain, with a cancellable TCP socket, TLS that also knows
    // the pins, old SHOUTcast servers' ICY answers read as HTTP, and a limit
    // on a quiet read.
    let connector =
        ().chain(ConnectProxyConnector::default())
            .chain(CancelTcpConnector)
            .chain(PinnedTls::new(trust))
            .chain(IcyStatus)
            .chain(IdleLimit(idle));
    ureq::Agent::with_parts(config, connector, resolver)
}

thread_local! {
    static CANCEL_FLAGS: RefCell<Vec<Arc<AtomicBool>>> = const { RefCell::new(Vec::new()) };
}

struct ActiveSocket {
    id: u64,
    flags: Vec<Arc<AtomicBool>>,
    stream: Arc<TcpStream>,
}

fn active_sockets() -> &'static Mutex<Vec<ActiveSocket>> {
    static SOCKETS: OnceLock<Mutex<Vec<ActiveSocket>>> = OnceLock::new();
    SOCKETS.get_or_init(|| Mutex::new(Vec::new()))
}

static NEXT_SOCKET_ID: AtomicU64 = AtomicU64::new(1);

const MAX_CONCURRENT_CONNECTS: usize = 32;
const CONNECT_POLL_STEP: Duration = Duration::from_millis(25);
const DEFAULT_CONNECT_TIMEOUT: Duration = Duration::from_secs(10);
const MAX_CONNECT_ADDRS: usize = 4;
const PER_ADDR_CONNECT_CAP: Duration = Duration::from_millis(2500);

fn select_connect_addrs(addrs: &[SocketAddr], max: usize) -> Vec<SocketAddr> {
    let mut out = Vec::with_capacity(addrs.len().min(max));
    let Some(&first) = addrs.first() else {
        return out;
    };
    let primary_v6 = first.is_ipv6();
    let mut primary = addrs.iter().copied().filter(|a| a.is_ipv6() == primary_v6);
    let mut secondary = addrs.iter().copied().filter(|a| a.is_ipv6() != primary_v6);
    while out.len() < max {
        let mut pushed = false;
        if let Some(a) = primary.next() {
            out.push(a);
            pushed = true;
        }
        if out.len() < max
            && let Some(a) = secondary.next()
        {
            out.push(a);
            pushed = true;
        }
        if !pushed {
            break;
        }
    }
    out
}

struct ConnectLimiter {
    active: Mutex<usize>,
    wake: Condvar,
}

fn connect_limiter() -> &'static ConnectLimiter {
    static LIMITER: OnceLock<ConnectLimiter> = OnceLock::new();
    LIMITER.get_or_init(|| ConnectLimiter { active: Mutex::new(0), wake: Condvar::new() })
}

struct ConnectSlotGuard;

impl ConnectSlotGuard {
    fn acquire(deadline: Instant, reason: ureq::Timeout) -> Result<Self, ureq::Error> {
        let limiter = connect_limiter();
        let mut active = limiter.active.lock().unwrap_or_else(|e| e.into_inner());
        loop {
            if current_cancelled() {
                return Err(cancelled_error());
            }
            if *active < MAX_CONCURRENT_CONNECTS {
                *active += 1;
                return Ok(Self);
            }
            let remaining = deadline.saturating_duration_since(Instant::now());
            if remaining.is_zero() {
                return Err(ureq::Error::Timeout(reason));
            }
            let step = remaining.min(CONNECT_POLL_STEP);
            active = limiter.wake.wait_timeout(active, step).unwrap_or_else(|e| e.into_inner()).0;
        }
    }
}

impl Drop for ConnectSlotGuard {
    fn drop(&mut self) {
        let limiter = connect_limiter();
        let mut active = limiter.active.lock().unwrap_or_else(|e| e.into_inner());
        *active = active.saturating_sub(1);
        limiter.wake.notify_all();
    }
}

/// Marks `flag` cancelled and immediately shuts down every active HTTP socket
/// running under it so blocked opens and reads abort right away instead of
/// holding server slots until timeout.
pub fn cancel(flag: &Arc<AtomicBool>) {
    flag.store(true, Ordering::SeqCst);
    shutdown_cancelled();
    connect_limiter().wake.notify_all();
}

fn shutdown_cancelled() {
    let doomed: Vec<Arc<TcpStream>> = {
        let mut sockets = active_sockets().lock().unwrap_or_else(|e| e.into_inner());
        let mut out = Vec::new();
        let mut i = 0;
        while i < sockets.len() {
            if sockets[i].flags.iter().any(|f| f.load(Ordering::SeqCst)) {
                out.push(sockets.swap_remove(i).stream);
            } else {
                i += 1;
            }
        }
        out
    };
    for stream in doomed {
        let _ = stream.shutdown(Shutdown::Both);
    }
}

pub(crate) struct CancelScope {
    pushed: bool,
}

impl CancelScope {
    pub(crate) fn enter(flag: Option<Arc<AtomicBool>>) -> Self {
        match flag {
            Some(flag) => {
                CANCEL_FLAGS.with(|cell| cell.borrow_mut().push(flag));
                Self { pushed: true }
            }
            None => Self { pushed: false },
        }
    }
}

impl Drop for CancelScope {
    fn drop(&mut self) {
        if self.pushed {
            CANCEL_FLAGS.with(|cell| {
                cell.borrow_mut().pop();
            });
        }
    }
}

fn current_cancel_flags() -> Vec<Arc<AtomicBool>> {
    CANCEL_FLAGS.with(|cell| cell.borrow().clone())
}

fn current_cancelled() -> bool {
    CANCEL_FLAGS.with(|cell| cell.borrow().iter().any(|f| f.load(Ordering::SeqCst)))
}

fn cancelled_error() -> ureq::Error {
    ureq::Error::Io(io::Error::new(io::ErrorKind::ConnectionAborted, "cancelled"))
}

struct SocketCancelGuard {
    id: Option<u64>,
    flags: Vec<Arc<AtomicBool>>,
}

impl SocketCancelGuard {
    fn enter(stream: &TcpStream, cancel_handle: Option<&Arc<TcpStream>>) -> Result<Self, ureq::Error> {
        let flags = current_cancel_flags();
        if flags.is_empty() {
            return Ok(Self { id: None, flags });
        }
        let mut sockets = active_sockets().lock().unwrap_or_else(|e| e.into_inner());
        if flags.iter().any(|f| f.load(Ordering::SeqCst)) {
            drop(sockets);
            let _ = stream.shutdown(Shutdown::Both);
            return Err(cancelled_error());
        }
        if let Some(handle) = cancel_handle {
            let id = NEXT_SOCKET_ID.fetch_add(1, Ordering::Relaxed);
            sockets.push(ActiveSocket { id, flags: flags.clone(), stream: handle.clone() });
            Ok(Self { id: Some(id), flags })
        } else {
            Ok(Self { id: None, flags })
        }
    }

    fn was_cancelled(&self) -> bool {
        self.flags.iter().any(|f| f.load(Ordering::SeqCst))
    }
}

impl Drop for SocketCancelGuard {
    fn drop(&mut self) {
        if let Some(id) = self.id {
            let mut sockets = active_sockets().lock().unwrap_or_else(|e| e.into_inner());
            if let Some(pos) = sockets.iter().position(|s| s.id == id) {
                sockets.swap_remove(pos);
            }
        }
    }
}

#[derive(Debug, Default)]
struct CancelTcpConnector;

impl<In: Transport> Connector<In> for CancelTcpConnector {
    type Out = Either<In, CancelTcpTransport>;

    fn connect(
        &self,
        details: &ConnectionDetails,
        chained: Option<In>,
    ) -> Result<Option<Self::Out>, ureq::Error> {
        if let Some(transport) = chained {
            return Ok(Some(Either::A(transport)));
        }
        if current_cancelled() {
            return Err(cancelled_error());
        }
        let timeout = effective_timeout(details.timeout)?;
        let overall_deadline = Instant::now() + timeout.unwrap_or(DEFAULT_CONNECT_TIMEOUT);
        let addrs = select_connect_addrs(&details.addrs, MAX_CONNECT_ADDRS);
        let mut last_err = None;
        for &addr in &addrs {
            if current_cancelled() {
                return Err(cancelled_error());
            }
            let _slot = ConnectSlotGuard::acquire(overall_deadline, details.timeout.reason)?;
            let remaining = overall_deadline.saturating_duration_since(Instant::now());
            if remaining.is_zero() {
                return Err(ureq::Error::Timeout(details.timeout.reason));
            }
            let addr_budget = if addrs.len() > 1 { remaining.min(PER_ADDR_CONNECT_CAP) } else { remaining };
            let addr_deadline = Instant::now() + addr_budget;
            match connect_cancellable(addr, addr_deadline, details.timeout.reason) {
                Ok(stream) => {
                    let _ = stream.set_nodelay(true);
                    if current_cancelled() {
                        let _ = stream.shutdown(Shutdown::Both);
                        return Err(cancelled_error());
                    }
                    let cancel_handle = stream.try_clone().ok().map(Arc::new);
                    let buffers = LazyBuffers::new(
                        details.config.input_buffer_size(),
                        details.config.output_buffer_size(),
                    );
                    return Ok(Some(Either::B(CancelTcpTransport {
                        stream,
                        cancel_handle,
                        buffers,
                        closed: false,
                    })));
                }
                Err(e) => {
                    if current_cancelled() {
                        return Err(cancelled_error());
                    }
                    last_err = Some(e);
                }
            }
        }
        match last_err {
            Some(e) => Err(e),
            None => Err(ureq::Error::HostNotFound),
        }
    }
}

#[cfg(target_os = "linux")]
fn connect_cancellable(
    addr: SocketAddr,
    deadline: Instant,
    reason: ureq::Timeout,
) -> Result<TcpStream, ureq::Error> {
    use std::os::fd::{AsRawFd, FromRawFd, OwnedFd};

    const AF_INET: i32 = 2;
    const AF_INET6: i32 = 10;
    const SOCK_STREAM: i32 = 1;
    const SOCK_NONBLOCK: i32 = 0o4000;
    const SOCK_CLOEXEC: i32 = 0o2000000;
    const SOL_SOCKET: i32 = 1;
    const SO_ERROR: i32 = 4;
    const EINPROGRESS: i32 = 115;
    const POLLOUT: i16 = 0x0004;

    #[repr(C)]
    struct SockAddrIn {
        sin_family: u16,
        sin_port: u16,
        sin_addr: u32,
        sin_zero: [u8; 8],
    }

    #[repr(C)]
    struct SockAddrIn6 {
        sin6_family: u16,
        sin6_port: u16,
        sin6_flowinfo: u32,
        sin6_addr: [u8; 16],
        sin6_scope_id: u32,
    }

    #[repr(C)]
    struct PollFd {
        fd: i32,
        events: i16,
        revents: i16,
    }

    unsafe extern "C" {
        fn socket(domain: i32, ty: i32, protocol: i32) -> i32;
        fn connect(fd: i32, addr: *const u8, len: u32) -> i32;
        fn poll(fds: *mut PollFd, nfds: usize, timeout: i32) -> i32;
        fn getsockopt(fd: i32, level: i32, optname: i32, optval: *mut u8, optlen: *mut u32) -> i32;
    }

    let domain = match addr {
        SocketAddr::V4(_) => AF_INET,
        SocketAddr::V6(_) => AF_INET6,
    };
    let raw_fd = unsafe { socket(domain, SOCK_STREAM | SOCK_NONBLOCK | SOCK_CLOEXEC, 0) };
    if raw_fd < 0 {
        return Err(ureq::Error::Io(io::Error::last_os_error()));
    }
    let owned = unsafe { OwnedFd::from_raw_fd(raw_fd) };
    let rc = match addr {
        SocketAddr::V4(v4) => {
            let sa = SockAddrIn {
                sin_family: AF_INET as u16,
                sin_port: v4.port().to_be(),
                sin_addr: u32::from_ne_bytes(v4.ip().octets()),
                sin_zero: [0; 8],
            };
            unsafe {
                connect(
                    owned.as_raw_fd(),
                    (&raw const sa).cast::<u8>(),
                    std::mem::size_of::<SockAddrIn>() as u32,
                )
            }
        }
        SocketAddr::V6(v6) => {
            let sa = SockAddrIn6 {
                sin6_family: AF_INET6 as u16,
                sin6_port: v6.port().to_be(),
                sin6_flowinfo: v6.flowinfo().to_be(),
                sin6_addr: v6.ip().octets(),
                sin6_scope_id: v6.scope_id(),
            };
            unsafe {
                connect(
                    owned.as_raw_fd(),
                    (&raw const sa).cast::<u8>(),
                    std::mem::size_of::<SockAddrIn6>() as u32,
                )
            }
        }
    };
    if rc < 0 {
        let err = io::Error::last_os_error();
        if err.raw_os_error() != Some(EINPROGRESS) && err.kind() != io::ErrorKind::WouldBlock {
            return Err(ureq::Error::Io(err));
        }
        loop {
            if current_cancelled() {
                return Err(cancelled_error());
            }
            let remaining = deadline.saturating_duration_since(Instant::now());
            if remaining.is_zero() {
                return Err(ureq::Error::Timeout(reason));
            }
            let wait_ms = remaining.min(CONNECT_POLL_STEP).as_millis().clamp(1, i32::MAX as u128) as i32;
            let mut pfd = PollFd { fd: owned.as_raw_fd(), events: POLLOUT, revents: 0 };
            let polled = unsafe { poll(&raw mut pfd, 1, wait_ms) };
            if polled < 0 {
                let err = io::Error::last_os_error();
                if err.kind() == io::ErrorKind::Interrupted {
                    continue;
                }
                return Err(ureq::Error::Io(err));
            }
            if polled == 0 {
                continue;
            }
            let mut so_err: i32 = 0;
            let mut opt_len = std::mem::size_of::<i32>() as u32;
            let got = unsafe {
                getsockopt(
                    owned.as_raw_fd(),
                    SOL_SOCKET,
                    SO_ERROR,
                    (&raw mut so_err).cast::<u8>(),
                    &raw mut opt_len,
                )
            };
            if got < 0 {
                return Err(ureq::Error::Io(io::Error::last_os_error()));
            }
            if so_err != 0 {
                return Err(ureq::Error::Io(io::Error::from_raw_os_error(so_err)));
            }
            break;
        }
    }
    let stream = TcpStream::from(owned);
    stream.set_nonblocking(false).map_err(ureq::Error::Io)?;
    Ok(stream)
}

#[cfg(target_os = "macos")]
fn connect_cancellable(
    addr: SocketAddr,
    deadline: Instant,
    reason: ureq::Timeout,
) -> Result<TcpStream, ureq::Error> {
    use std::os::fd::{AsRawFd, FromRawFd, OwnedFd};

    const AF_INET: i32 = 2;
    const AF_INET6: i32 = 30;
    const SOCK_STREAM: i32 = 1;
    const F_SETFD: i32 = 2;
    const FD_CLOEXEC: i32 = 1;
    const F_GETFL: i32 = 3;
    const F_SETFL: i32 = 4;
    const O_NONBLOCK: i32 = 0x0004;
    const SOL_SOCKET: i32 = 0xffff;
    const SO_ERROR: i32 = 0x1007;
    const SO_NOSIGPIPE: i32 = 0x1022;
    const EINPROGRESS: i32 = 36;
    const POLLOUT: i16 = 0x0004;

    #[repr(C)]
    struct SockAddrIn {
        sin_len: u8,
        sin_family: u8,
        sin_port: u16,
        sin_addr: u32,
        sin_zero: [u8; 8],
    }

    #[repr(C)]
    struct SockAddrIn6 {
        sin6_len: u8,
        sin6_family: u8,
        sin6_port: u16,
        sin6_flowinfo: u32,
        sin6_addr: [u8; 16],
        sin6_scope_id: u32,
    }

    #[repr(C)]
    struct PollFd {
        fd: i32,
        events: i16,
        revents: i16,
    }

    unsafe extern "C" {
        fn socket(domain: i32, ty: i32, protocol: i32) -> i32;
        fn fcntl(fd: i32, cmd: i32, ...) -> i32;
        fn connect(fd: i32, addr: *const u8, len: u32) -> i32;
        fn poll(fds: *mut PollFd, nfds: u32, timeout: i32) -> i32;
        fn getsockopt(fd: i32, level: i32, optname: i32, optval: *mut u8, optlen: *mut u32) -> i32;
        fn setsockopt(fd: i32, level: i32, optname: i32, optval: *const u8, optlen: u32) -> i32;
    }

    let domain = match addr {
        SocketAddr::V4(_) => AF_INET,
        SocketAddr::V6(_) => AF_INET6,
    };
    let raw_fd = unsafe { socket(domain, SOCK_STREAM, 0) };
    if raw_fd < 0 {
        return Err(ureq::Error::Io(io::Error::last_os_error()));
    }
    let owned = unsafe { OwnedFd::from_raw_fd(raw_fd) };
    if unsafe { fcntl(owned.as_raw_fd(), F_SETFD, FD_CLOEXEC) } < 0 {
        return Err(ureq::Error::Io(io::Error::last_os_error()));
    }
    let nosigpipe: i32 = 1;
    if unsafe {
        setsockopt(
            owned.as_raw_fd(),
            SOL_SOCKET,
            SO_NOSIGPIPE,
            (&raw const nosigpipe).cast::<u8>(),
            std::mem::size_of::<i32>() as u32,
        )
    } < 0
    {
        return Err(ureq::Error::Io(io::Error::last_os_error()));
    }
    let flags = unsafe { fcntl(owned.as_raw_fd(), F_GETFL) };
    if flags < 0 || unsafe { fcntl(owned.as_raw_fd(), F_SETFL, flags | O_NONBLOCK) } < 0 {
        return Err(ureq::Error::Io(io::Error::last_os_error()));
    }
    let rc = match addr {
        SocketAddr::V4(v4) => {
            let sa = SockAddrIn {
                sin_len: std::mem::size_of::<SockAddrIn>() as u8,
                sin_family: AF_INET as u8,
                sin_port: v4.port().to_be(),
                sin_addr: u32::from_ne_bytes(v4.ip().octets()),
                sin_zero: [0; 8],
            };
            unsafe {
                connect(
                    owned.as_raw_fd(),
                    (&raw const sa).cast::<u8>(),
                    std::mem::size_of::<SockAddrIn>() as u32,
                )
            }
        }
        SocketAddr::V6(v6) => {
            let sa = SockAddrIn6 {
                sin6_len: std::mem::size_of::<SockAddrIn6>() as u8,
                sin6_family: AF_INET6 as u8,
                sin6_port: v6.port().to_be(),
                sin6_flowinfo: v6.flowinfo().to_be(),
                sin6_addr: v6.ip().octets(),
                sin6_scope_id: v6.scope_id(),
            };
            unsafe {
                connect(
                    owned.as_raw_fd(),
                    (&raw const sa).cast::<u8>(),
                    std::mem::size_of::<SockAddrIn6>() as u32,
                )
            }
        }
    };
    if rc < 0 {
        let err = io::Error::last_os_error();
        if err.raw_os_error() != Some(EINPROGRESS) && err.kind() != io::ErrorKind::WouldBlock {
            return Err(ureq::Error::Io(err));
        }
        loop {
            if current_cancelled() {
                return Err(cancelled_error());
            }
            let remaining = deadline.saturating_duration_since(Instant::now());
            if remaining.is_zero() {
                return Err(ureq::Error::Timeout(reason));
            }
            let wait_ms = remaining.min(CONNECT_POLL_STEP).as_millis().clamp(1, i32::MAX as u128) as i32;
            let mut pfd = PollFd { fd: owned.as_raw_fd(), events: POLLOUT, revents: 0 };
            let polled = unsafe { poll(&raw mut pfd, 1, wait_ms) };
            if polled < 0 {
                let err = io::Error::last_os_error();
                if err.kind() == io::ErrorKind::Interrupted {
                    continue;
                }
                return Err(ureq::Error::Io(err));
            }
            if polled == 0 {
                continue;
            }
            let mut so_err: i32 = 0;
            let mut opt_len = std::mem::size_of::<i32>() as u32;
            let got = unsafe {
                getsockopt(
                    owned.as_raw_fd(),
                    SOL_SOCKET,
                    SO_ERROR,
                    (&raw mut so_err).cast::<u8>(),
                    &raw mut opt_len,
                )
            };
            if got < 0 {
                return Err(ureq::Error::Io(io::Error::last_os_error()));
            }
            if so_err != 0 {
                return Err(ureq::Error::Io(io::Error::from_raw_os_error(so_err)));
            }
            break;
        }
    }
    let stream = TcpStream::from(owned);
    stream.set_nonblocking(false).map_err(ureq::Error::Io)?;
    Ok(stream)
}

#[cfg(windows)]
fn connect_cancellable(
    addr: SocketAddr,
    deadline: Instant,
    reason: ureq::Timeout,
) -> Result<TcpStream, ureq::Error> {
    use std::os::windows::io::{AsRawSocket, FromRawSocket, OwnedSocket};

    const AF_INET: i32 = 2;
    const AF_INET6: i32 = 23;
    const SOCK_STREAM: i32 = 1;
    const IPPROTO_TCP: i32 = 6;
    const FIONBIO: i32 = 0x8004_667eu32 as i32;
    const SOL_SOCKET: i32 = 0xffff;
    const SO_ERROR: i32 = 0x1007;
    const WSAEWOULDBLOCK: i32 = 10035;
    const WSAEINPROGRESS: i32 = 10036;
    const WSA_FLAG_OVERLAPPED: u32 = 0x01;
    const WSA_FLAG_NO_HANDLE_INHERIT: u32 = 0x80;
    const INVALID_SOCKET: usize = !0usize;

    #[repr(C)]
    struct SockAddrIn {
        sin_family: u16,
        sin_port: u16,
        sin_addr: u32,
        sin_zero: [u8; 8],
    }

    #[repr(C)]
    struct SockAddrIn6 {
        sin6_family: u16,
        sin6_port: u16,
        sin6_flowinfo: u32,
        sin6_addr: [u8; 16],
        sin6_scope_id: u32,
    }

    #[repr(C)]
    struct FdSet {
        fd_count: u32,
        fd_array: [usize; 64],
    }

    #[repr(C)]
    struct TimeVal {
        tv_sec: i32,
        tv_usec: i32,
    }

    #[link(name = "ws2_32")]
    unsafe extern "system" {
        fn WSAStartup(version_requested: u16, wsa_data: *mut [u64; 64]) -> i32;
        fn WSASocketW(
            af: i32,
            ty: i32,
            protocol: i32,
            protocol_info: *mut u8,
            g: u32,
            flags: u32,
        ) -> usize;
        fn ioctlsocket(s: usize, cmd: i32, argp: *mut u32) -> i32;
        fn connect(s: usize, name: *const u8, namelen: i32) -> i32;
        fn WSAGetLastError() -> i32;
        fn select(
            nfds: i32,
            readfds: *mut FdSet,
            writefds: *mut FdSet,
            exceptfds: *mut FdSet,
            timeout: *const TimeVal,
        ) -> i32;
        fn getsockopt(s: usize, level: i32, optname: i32, optval: *mut u8, optlen: *mut i32) -> i32;
    }

    static WSA_INIT: OnceLock<()> = OnceLock::new();
    WSA_INIT.get_or_init(|| {
        let mut data = [0u64; 64];
        let _ = unsafe { WSAStartup(0x0202, &raw mut data) };
    });

    let domain = match addr {
        SocketAddr::V4(_) => AF_INET,
        SocketAddr::V6(_) => AF_INET6,
    };
    let raw = unsafe {
        WSASocketW(
            domain,
            SOCK_STREAM,
            IPPROTO_TCP,
            std::ptr::null_mut(),
            0,
            WSA_FLAG_OVERLAPPED | WSA_FLAG_NO_HANDLE_INHERIT,
        )
    };
    if raw == INVALID_SOCKET {
        let code = unsafe { WSAGetLastError() };
        return Err(ureq::Error::Io(io::Error::from_raw_os_error(code)));
    }
    let owned = unsafe { OwnedSocket::from_raw_socket(raw as u64) };
    let sock = owned.as_raw_socket() as usize;
    let mut nonblocking = 1u32;
    if unsafe { ioctlsocket(sock, FIONBIO, &raw mut nonblocking) } != 0 {
        let code = unsafe { WSAGetLastError() };
        return Err(ureq::Error::Io(io::Error::from_raw_os_error(code)));
    }
    let rc = match addr {
        SocketAddr::V4(v4) => {
            let sa = SockAddrIn {
                sin_family: AF_INET as u16,
                sin_port: v4.port().to_be(),
                sin_addr: u32::from_ne_bytes(v4.ip().octets()),
                sin_zero: [0; 8],
            };
            unsafe { connect(sock, (&raw const sa).cast::<u8>(), std::mem::size_of::<SockAddrIn>() as i32) }
        }
        SocketAddr::V6(v6) => {
            let sa = SockAddrIn6 {
                sin6_family: AF_INET6 as u16,
                sin6_port: v6.port().to_be(),
                sin6_flowinfo: v6.flowinfo().to_be(),
                sin6_addr: v6.ip().octets(),
                sin6_scope_id: v6.scope_id(),
            };
            unsafe { connect(sock, (&raw const sa).cast::<u8>(), std::mem::size_of::<SockAddrIn6>() as i32) }
        }
    };
    if rc != 0 {
        let code = unsafe { WSAGetLastError() };
        if code != WSAEWOULDBLOCK && code != WSAEINPROGRESS {
            return Err(ureq::Error::Io(io::Error::from_raw_os_error(code)));
        }
        loop {
            if current_cancelled() {
                return Err(cancelled_error());
            }
            let remaining = deadline.saturating_duration_since(Instant::now());
            if remaining.is_zero() {
                return Err(ureq::Error::Timeout(reason));
            }
            let step = remaining.min(CONNECT_POLL_STEP);
            let tv = TimeVal {
                tv_sec: step.as_secs().min(i32::MAX as u64) as i32,
                tv_usec: step.subsec_micros().max(1) as i32,
            };
            let mut write_set = FdSet { fd_count: 1, fd_array: [0; 64] };
            write_set.fd_array[0] = sock;
            let mut except_set = FdSet { fd_count: 1, fd_array: [0; 64] };
            except_set.fd_array[0] = sock;
            let ready = unsafe {
                select(0, std::ptr::null_mut(), &raw mut write_set, &raw mut except_set, &raw const tv)
            };
            if ready < 0 {
                let code = unsafe { WSAGetLastError() };
                return Err(ureq::Error::Io(io::Error::from_raw_os_error(code)));
            }
            if ready == 0 {
                continue;
            }
            let mut so_err: i32 = 0;
            let mut opt_len = std::mem::size_of::<i32>() as i32;
            if unsafe {
                getsockopt(sock, SOL_SOCKET, SO_ERROR, (&raw mut so_err).cast::<u8>(), &raw mut opt_len)
            } != 0
            {
                let code = unsafe { WSAGetLastError() };
                return Err(ureq::Error::Io(io::Error::from_raw_os_error(code)));
            }
            if so_err != 0 {
                return Err(ureq::Error::Io(io::Error::from_raw_os_error(so_err)));
            }
            if except_set.fd_count > 0 {
                return Err(ureq::Error::Io(io::Error::new(
                    io::ErrorKind::ConnectionRefused,
                    "connect failed",
                )));
            }
            break;
        }
    }
    let stream = TcpStream::from(owned);
    stream.set_nonblocking(false).map_err(ureq::Error::Io)?;
    Ok(stream)
}

#[cfg(not(any(target_os = "linux", target_os = "macos", windows)))]
fn connect_cancellable(
    addr: SocketAddr,
    deadline: Instant,
    reason: ureq::Timeout,
) -> Result<TcpStream, ureq::Error> {
    let remaining = deadline.saturating_duration_since(Instant::now());
    if remaining.is_zero() {
        return Err(ureq::Error::Timeout(reason));
    }
    TcpStream::connect_timeout(&addr, remaining).map_err(|e| {
        if matches!(e.kind(), io::ErrorKind::TimedOut | io::ErrorKind::WouldBlock) {
            ureq::Error::Timeout(reason)
        } else {
            ureq::Error::Io(e)
        }
    })
}

#[derive(Debug)]
struct CancelTcpTransport {
    stream: TcpStream,
    // Pre-cloned handle shared with ActiveSocket during I/O so reads/writes
    // avoid per-call OS handle duplication (`dup`/`WSADuplicateSocketW`).
    cancel_handle: Option<Arc<TcpStream>>,
    buffers: LazyBuffers,
    closed: bool,
}

impl Transport for CancelTcpTransport {
    fn buffers(&mut self) -> &mut dyn Buffers {
        &mut self.buffers
    }

    fn transmit_output(&mut self, amount: usize, timeout: NextTimeout) -> Result<(), ureq::Error> {
        if self.closed {
            return Err(cancelled_error());
        }
        let wait = effective_timeout(timeout)?;
        let _ = self.stream.set_write_timeout(wait);
        let guard = SocketCancelGuard::enter(&self.stream, self.cancel_handle.as_ref())?;
        let output = &self.buffers.output()[..amount];
        let res = self.stream.write_all(output);
        let cancelled = guard.was_cancelled();
        drop(guard);
        if cancelled {
            self.closed = true;
            return Err(cancelled_error());
        }
        match res {
            Ok(()) => Ok(()),
            Err(e) if matches!(e.kind(), io::ErrorKind::TimedOut | io::ErrorKind::WouldBlock) => {
                self.closed = true;
                Err(ureq::Error::Timeout(timeout.reason))
            }
            Err(e) => {
                self.closed = true;
                Err(ureq::Error::Io(e))
            }
        }
    }

    fn await_input(&mut self, timeout: NextTimeout) -> Result<bool, ureq::Error> {
        if self.closed {
            return Err(cancelled_error());
        }
        let wait = effective_timeout(timeout)?;
        let _ = self.stream.set_read_timeout(wait);
        let guard = SocketCancelGuard::enter(&self.stream, self.cancel_handle.as_ref())?;
        let input = self.buffers.input_append_buf();
        let res = self.stream.read(input);
        let cancelled = guard.was_cancelled();
        drop(guard);
        if cancelled {
            self.closed = true;
            return Err(cancelled_error());
        }
        match res {
            Ok(0) => {
                self.buffers.input_appended(0);
                Ok(false)
            }
            Ok(n) => {
                self.buffers.input_appended(n);
                Ok(true)
            }
            Err(e) if matches!(e.kind(), io::ErrorKind::TimedOut | io::ErrorKind::WouldBlock) => {
                self.closed = true;
                Err(ureq::Error::Timeout(timeout.reason))
            }
            Err(e) => {
                self.closed = true;
                Err(ureq::Error::Io(e))
            }
        }
    }

    fn is_open(&mut self) -> bool {
        if self.closed {
            return false;
        }
        if self.stream.set_nonblocking(true).is_err() {
            self.closed = true;
            return false;
        }
        let mut probe = [0u8; 1];
        let open = match self.stream.peek(&mut probe) {
            Ok(0) => false,
            Ok(_) => true,
            Err(e) if e.kind() == io::ErrorKind::WouldBlock => true,
            Err(_) => false,
        };
        if self.stream.set_nonblocking(false).is_err() {
            self.closed = true;
            return false;
        }
        if !open {
            self.closed = true;
        }
        open
    }

    fn is_tls(&self) -> bool {
        false
    }
}

fn effective_timeout(timeout: NextTimeout) -> Result<Option<Duration>, ureq::Error> {
    if timeout.after.is_not_happening() {
        return Ok(None);
    }
    let wait = *timeout.after;
    if wait.is_zero() {
        return Err(ureq::Error::Timeout(timeout.reason));
    }
    Ok(Some(wait))
}

/// The longest a connection may give nothing while it is read. With no
/// deadline for a body, a read from a server that went quiet without
/// closing waited for ever, and its fetch thread with it, holding the
/// stream's whole window of memory after the stream itself was let go.
const IDLE_LIMIT: Duration = Duration::from_secs(30);

/// A link in the connection chain that gives up a read waiting longer than
/// IDLE_LIMIT for its next bytes, as a timeout.
#[derive(Debug)]
struct IdleLimit(Duration);

impl<In: Transport> Connector<In> for IdleLimit {
    type Out = IdleTransport<In>;

    fn connect(
        &self,
        _details: &ConnectionDetails,
        chained: Option<In>,
    ) -> Result<Option<Self::Out>, ureq::Error> {
        Ok(chained.map(|inner| IdleTransport { inner, limit: self.0 }))
    }
}

#[derive(Debug)]
struct IdleTransport<In> {
    inner: In,
    limit: Duration,
}

impl<In: Transport> Transport for IdleTransport<In> {
    fn buffers(&mut self) -> &mut dyn Buffers {
        self.inner.buffers()
    }

    fn transmit_output(&mut self, amount: usize, timeout: NextTimeout) -> Result<(), ureq::Error> {
        self.inner.transmit_output(amount, timeout)
    }

    fn await_input(&mut self, timeout: NextTimeout) -> Result<bool, ureq::Error> {
        self.inner.await_input(idle_limited(timeout, self.limit))
    }

    fn is_open(&mut self) -> bool {
        self.inner.is_open()
    }

    fn is_tls(&self) -> bool {
        self.inner.is_tls()
    }
}

/// The wait for input, at most `limit`.
fn idle_limited(timeout: NextTimeout, limit: Duration) -> NextTimeout {
    if timeout.after.is_not_happening() || *timeout.after > limit {
        NextTimeout {
            after: ureq::unversioned::transport::time::Duration::Exact(limit),
            reason: timeout.reason,
        }
    } else {
        timeout
    }
}

// A client with no pins, for streams opened outside an engine.
fn untrusting_agent() -> &'static ureq::Agent {
    static AGENT: OnceLock<ureq::Agent> = OnceLock::new();
    AGENT.get_or_init(|| agent(Arc::new(Trust::default())))
}

/// A stream being read.
pub struct HttpSource {
    shared: Arc<Shared>,
    pos: u64,
}

struct Shared {
    url: String,
    opts: HttpOptions,
    len: Option<u64>,
    duration_ms: Option<u64>,
    content_type: Option<String>,
    // The first answer was a range (206 with Content-Range).
    partial: bool,
    state: Mutex<State>,
    wake: Condvar,
    // Held while the reader or any fetch thread still has this.
    _live: Live,
}

struct State {
    buf: VecDeque<u8>,
    buf_start: u64,
    reader_pos: u64,
    // Each fetch thread writes only while its generation is current.
    generation: u64,
    // Cancelled when the stream drops or restarts, aborting the active fetch socket.
    gen_cancel: Arc<AtomicBool>,
    ranges: bool,
    eof: bool,
    failure: Option<Failure>,
    closed: bool,
    last_progress: Instant,
    stalls: u32,
    // A live stream's titles the reader has not reached, by where they start.
    titles: VecDeque<(u64, StreamMeta)>,
    last_title: Option<StreamMeta>,
}

impl State {
    fn buf_end(&self) -> u64 {
        self.buf_start + self.buf.len() as u64
    }
}

// A response's body, and how many audio bytes its server puts between
// in-stream titles.
type Body = (ureq::BodyReader<'static>, Option<usize>);

/// A server's answer, its body not read yet.
pub(crate) type Answer = ureq::http::Response<ureq::Body>;

// What asking for bytes from an offset gave.
enum Opened {
    // The body, and how many bytes of it to skip to reach the offset.
    Body(Body, u64),
    // Nothing left at that offset.
    End,
}

impl HttpSource {
    /// Opens a stream, failing fast when the server says no.
    pub fn open(url: &str, opts: HttpOptions) -> Result<Self, Failure> {
        let live = opts.live;
        let response = request(url, &opts, 0)?;
        if opts.cancel.as_ref().is_some_and(|c| c.load(Ordering::Acquire)) {
            return Err(Failure::new(ErrorKind::Network, "cancelled"));
        }
        let status = response.status().as_u16();
        let header = |name: &str| {
            response.headers().get(name).and_then(|v| v.to_str().ok()).map(|s| s.trim().to_string())
        };
        let content_type = header("content-type");
        // No song is a web page, and no server refuses one the way a gateway
        // does: either is a sign-in page that answered in the server's place.
        // Live radio plays whatever its station sends.
        let html = !live && is_html(content_type.as_deref());
        let login = sends_login(url, &opts);
        let (ranges, len) = match status {
            200..300 if live => (false, None),
            401 | 403 if !live && refusal_is_sign_in_page(status, response.headers(), login) => {
                return Err(Failure::sign_in_page(status));
            }
            206 => (true, header("content-range").as_deref().and_then(range_total)),
            200 => (
                header("accept-ranges").is_some_and(|v| v.eq_ignore_ascii_case("bytes")),
                header("content-length").and_then(|v| v.parse().ok()),
            ),
            other => {
                return Err(Failure::http_with_retry_after(other, retry_after_secs(response.headers())));
            }
        };
        if html {
            return Err(Failure::sign_in_page(status));
        }
        let metaint = if live { metaint(&response) } else { None };
        let duration_ms = if live { None } else { header_duration_ms(response.headers()) };
        let gen_cancel = Arc::new(AtomicBool::new(false));
        let counted = Live::new(opts.stream_count);
        let shared = Arc::new(Shared {
            url: url.to_string(),
            opts,
            len,
            duration_ms,
            content_type,
            partial: status == 206 && !live,
            state: Mutex::new(State {
                buf: VecDeque::new(),
                buf_start: 0,
                reader_pos: 0,
                generation: 0,
                gen_cancel: gen_cancel.clone(),
                ranges,
                eof: false,
                failure: None,
                closed: false,
                last_progress: Instant::now(),
                stalls: 0,
                titles: VecDeque::new(),
                last_title: None,
            }),
            wake: Condvar::new(),
            _live: counted,
        });
        let body = response.into_body().into_reader();
        spawn_fetch(shared.clone(), 0, gen_cancel, 0, Some((body, metaint)));
        Ok(Self { shared, pos: 0 })
    }

    /// The type the server gave, like "audio/flac".
    pub fn content_type(&self) -> Option<&str> {
        self.shared.content_type.as_deref()
    }

    /// The duration announced by the server in response headers, when present.
    pub fn duration_ms(&self) -> Option<u64> {
        self.shared.duration_ms
    }

    /// Whether the server answers range requests.
    pub fn supports_ranges(&self) -> bool {
        self.shared.lock().ranges
    }

    /// Whether the server answered the first request with a range, so a
    /// jump far ahead costs one request rather than reading up to it.
    pub fn answered_with_range(&self) -> bool {
        self.shared.partial
    }

    #[cfg(test)]
    pub(crate) fn pending_titles_len(&self) -> usize {
        self.shared.lock().titles.len()
    }
}

impl Drop for HttpSource {
    fn drop(&mut self) {
        let old_cancel = {
            let mut state = self.shared.lock();
            state.closed = true;
            state.generation += 1;
            state.gen_cancel.clone()
        };
        cancel(&old_cancel);
        self.shared.wake.notify_all();
    }
}

impl Read for HttpSource {
    fn read(&mut self, out: &mut [u8]) -> io::Result<usize> {
        if out.is_empty() {
            return Ok(0);
        }
        let most = if self.shared.opts.live { LIVE_READ } else { out.len() };
        let len = most.min(out.len());
        let out = &mut out[..len];
        let shared = self.shared.clone();
        let mut state = shared.lock();
        loop {
            let cancelled = shared.opts.cancel.as_ref().is_some_and(|c| c.load(Ordering::Relaxed));
            if state.closed || cancelled {
                return Err(io::Error::other("stream closed"));
            }
            let end = state.buf_end();
            if self.pos >= state.buf_start && self.pos < end {
                let from = (self.pos - state.buf_start) as usize;
                let (a, b) = state.buf.as_slices();
                let n = if from < a.len() {
                    let n = out.len().min(a.len() - from);
                    out[..n].copy_from_slice(&a[from..from + n]);
                    n
                } else {
                    let from = from - a.len();
                    let n = out.len().min(b.len() - from);
                    out[..n].copy_from_slice(&b[from..from + n]);
                    n
                };
                self.pos += n as u64;
                state.reader_pos = self.pos;
                self.reach_titles(&mut state);
                self.set_starved(false);
                shared.wake.notify_all();
                return Ok(n);
            }
            if self.shared.len.is_some_and(|len| self.pos >= len) || (state.eof && self.pos >= end) {
                self.set_starved(false);
                return Ok(0);
            }
            if let Some(failure) = &state.failure {
                self.set_starved(false);
                return Err(failure.clone().into());
            }
            let jump = if state.ranges { RANGE_JUMP } else { u64::MAX };
            let away = self.pos < state.buf_start || self.pos > end.saturating_add(jump);
            if away && !shared.opts.live {
                restart(&shared, &mut state, self.pos);
            }
            state.reader_pos = self.pos;
            self.set_starved(true);
            let (next, _) = shared
                .wake
                .wait_timeout(state, Duration::from_millis(50))
                .unwrap_or_else(|e| e.into_inner());
            state = next;
            if !state.eof
                && state.failure.is_none()
                && state.last_progress.elapsed() > shared.opts.stall_timeout
            {
                state.stalls += 1;
                if shared.opts.by_time {
                    // Made on the way: its bytes from here may not be the ones
                    // a new request sends, so the deck opens it at its time.
                    log::warn!("a stream made on the way stalled");
                    state.generation += 1;
                    let old_cancel =
                        std::mem::replace(&mut state.gen_cancel, Arc::new(AtomicBool::new(false)));
                    cancel(&old_cancel);
                    state.failure = Some(Failure::reopen_at_time("the stream stopped arriving"));
                } else if state.stalls > shared.opts.max_retries {
                    state.failure = Some(Failure::new(ErrorKind::Network, "the stream stopped arriving"));
                } else {
                    log::warn!("stream stalled, connecting again");
                    let at = state.buf_end();
                    resume(&shared, &mut state, at);
                }
            }
        }
    }
}

impl HttpSource {
    // Hands on the titles the reader has now reached.
    fn reach_titles(&self, state: &mut State) {
        while state.titles.front().is_some_and(|(at, _)| *at <= self.pos) {
            let Some((_, title)) = state.titles.pop_front() else { break };
            if let Some(slot) = &self.shared.opts.titles {
                slot.put(title);
            }
        }
    }

    fn set_starved(&self, on: bool) {
        if let Some(flag) = &self.shared.opts.starved {
            flag.store(on, Ordering::Relaxed);
        }
    }
}

impl Seek for HttpSource {
    fn seek(&mut self, to: SeekFrom) -> io::Result<u64> {
        let target = match to {
            SeekFrom::Start(p) => Some(p),
            SeekFrom::Current(d) => self.pos.checked_add_signed(d),
            SeekFrom::End(d) => match self.shared.len {
                Some(len) => len.checked_add_signed(d),
                None => {
                    return Err(io::Error::new(
                        io::ErrorKind::Unsupported,
                        "the stream's length is not known",
                    ));
                }
            },
        };
        let target =
            target.ok_or_else(|| io::Error::new(io::ErrorKind::InvalidInput, "seek before the start"))?;
        let shared = self.shared.clone();
        let mut state = shared.lock();
        if shared.opts.live && target < state.buf_start {
            // Only what is held, or ahead by reading on.
            return Err(io::Error::new(io::ErrorKind::Unsupported, "a live stream cannot go back"));
        }
        self.pos = target;
        state.reader_pos = target;
        let jump = if state.ranges { RANGE_JUMP } else { u64::MAX };
        let within = target >= state.buf_start && target <= state.buf_end().saturating_add(jump);
        let past_end = shared.len.is_some_and(|len| target >= len);
        if !within && !past_end && !shared.opts.live {
            restart(&shared, &mut state, target);
        }
        shared.wake.notify_all();
        Ok(target)
    }
}

impl MediaSource for HttpSource {
    fn is_seekable(&self) -> bool {
        // Always, by asking again from the start at worst; never live.
        !self.shared.opts.live
    }

    fn byte_len(&self) -> Option<u64> {
        self.shared.len
    }
}

impl Shared {
    fn lock(&self) -> MutexGuard<'_, State> {
        self.state.lock().unwrap_or_else(|e| e.into_inner())
    }

    fn cancelled(&self) -> bool {
        self.opts.cancel.as_ref().is_some_and(|c| c.load(Ordering::Acquire))
    }

    fn wait_for_room(&self, generation: u64) -> bool {
        let mut state = self.lock();
        loop {
            if state.generation != generation || state.closed || self.cancelled() {
                return false;
            }
            let ahead = state.buf_end().saturating_sub(state.reader_pos);
            if ahead < self.opts.read_ahead as u64 {
                return true;
            }
            state = self
                .wake
                .wait_timeout(state, Duration::from_millis(50))
                .unwrap_or_else(|e| e.into_inner())
                .0;
        }
    }

    fn append(&self, generation: u64, bytes: &[u8], titles: &mut Vec<(usize, StreamMeta)>) -> bool {
        let mut state = self.lock();
        if state.generation != generation || state.closed || self.cancelled() {
            return false;
        }
        let end = state.buf_end();
        if self.opts.titles.is_some() {
            for (at, title) in titles.drain(..) {
                let unchanged = state.last_title.as_ref().map_or(title.is_empty(), |last| *last == title);
                if !unchanged {
                    state.last_title = Some(title.clone());
                    let entry = (end + at as u64, title);
                    if state.titles.len() >= MAX_ICY_TITLES {
                        if let Some(back) = state.titles.back_mut() {
                            *back = entry;
                        }
                    } else {
                        state.titles.push_back(entry);
                    }
                }
            }
        } else {
            titles.clear();
        }
        state.buf.extend(bytes);
        // Drop what the reader has left well behind.
        let behind = state.reader_pos.saturating_sub(state.buf_start);
        if behind > self.opts.keep_behind as u64 {
            let drop = ((behind - self.opts.keep_behind as u64) as usize).min(state.buf.len());
            state.buf.drain(..drop);
            state.buf_start += drop as u64;
        }
        state.last_progress = Instant::now();
        state.stalls = 0;
        self.wake.notify_all();
        true
    }

    fn finish(&self, generation: u64) {
        let mut state = self.lock();
        if state.generation == generation {
            state.eof = true;
            self.wake.notify_all();
        }
    }

    fn fail(&self, generation: u64, failure: Failure) {
        let mut state = self.lock();
        if state.generation == generation {
            state.failure = Some(failure);
            self.wake.notify_all();
        }
    }

    fn stale(&self, generation: u64) -> bool {
        if self.cancelled() {
            return true;
        }
        let state = self.lock();
        state.generation != generation || state.closed
    }

    // Asks for the bytes from `offset` on.
    fn open_at(&self, offset: u64) -> Result<Opened, Failure> {
        if self.len.is_some_and(|len| offset >= len) {
            return Ok(Opened::End);
        }
        let response = request(&self.url, &self.opts, offset)?;
        let status = response.status().as_u16();
        if self.opts.live {
            // Wherever the server is now, from the first byte it sends.
            return match status {
                200..300 => {
                    let metaint = metaint(&response);
                    Ok(Opened::Body((response.into_body().into_reader(), metaint), 0))
                }
                other => Err(Failure::http_with_retry_after(other, retry_after_secs(response.headers()))),
            };
        }
        // A sign-in page met on a later request, once a gateway's session has
        // run out, ends the song as it would have at the start.
        let html = is_html(response.headers().get("content-type").and_then(|v| v.to_str().ok()));
        let login = sends_login(&self.url, &self.opts);
        if self.opts.by_time && !html && !matches!(status, 401 | 403) {
            // A stream made on the way that its server now refuses, or sends
            // as another file, cannot go on by bytes.
            if !matches!(status, 200 | 206 | 416) {
                return Err(Failure::reopen_at_time(format!("server answered {status}")));
            }
            let answered =
                response.headers().get("content-type").and_then(|v| v.to_str().ok()).map(plain_type);
            let first = self.content_type.as_deref().map(plain_type);
            if answered.is_some() && first.is_some() && answered != first {
                return Err(Failure::reopen_at_time("the stream changed"));
            }
        }
        if !self.opts.by_time && status == 503 && offset > 0 {
            // A later part of a song refused as busy: the server let go of the
            // file the song was read from (Octo does, when a kept copy is
            // gone). Asking on for its bytes would mix two files, so the deck
            // opens the song again from its first byte.
            return Err(Failure::reopen_at_time("server answered 503 for a later part"));
        }
        match status {
            200 | 206 if html => Err(Failure::sign_in_page(status)),
            401 | 403 if refusal_is_sign_in_page(status, response.headers(), login) => {
                Err(Failure::sign_in_page(status))
            }
            206 => {
                let range = response.headers().get("content-range").and_then(|v| v.to_str().ok());
                // A part of a file of another whole length is another file (the
                // server began sending another version of the song): reading on
                // would join the bytes of two files.
                if let (Some(first), Some(total)) = (self.len, range.and_then(range_total))
                    && total != first
                {
                    let message =
                        format!("the server sent a part of another file ({total} bytes, not {first})");
                    return Err(Failure::new(ErrorKind::FileChanged, message));
                }
                let start = range.and_then(range_start).unwrap_or(offset);
                if start > offset {
                    return Err(Failure::new(ErrorKind::Network, "server sent the wrong range"));
                }
                Ok(Opened::Body((response.into_body().into_reader(), None), offset - start))
            }
            200 => {
                if offset > 0 {
                    self.lock().ranges = false;
                }
                Ok(Opened::Body((response.into_body().into_reader(), None), offset))
            }
            416 => Ok(Opened::End),
            other => Err(Failure::http_with_retry_after(other, retry_after_secs(response.headers()))),
        }
    }
}

// Starts over at `pos`, dropping what is held.
fn restart(shared: &Arc<Shared>, state: &mut State, pos: u64) {
    state.generation += 1;
    let next_cancel = Arc::new(AtomicBool::new(false));
    let old_cancel = std::mem::replace(&mut state.gen_cancel, next_cancel.clone());
    cancel(&old_cancel);
    state.buf.clear();
    state.buf_start = pos;
    state.eof = false;
    state.failure = None;
    state.last_progress = Instant::now();
    spawn_fetch(shared.clone(), state.generation, next_cancel, pos, None);
}

// Carries on from `pos`, the end of what is held.
fn resume(shared: &Arc<Shared>, state: &mut State, pos: u64) {
    state.generation += 1;
    let next_cancel = Arc::new(AtomicBool::new(false));
    let old_cancel = std::mem::replace(&mut state.gen_cancel, next_cancel.clone());
    cancel(&old_cancel);
    state.last_progress = Instant::now();
    spawn_fetch(shared.clone(), state.generation, next_cancel, pos, None);
}

fn spawn_fetch(
    shared: Arc<Shared>,
    generation: u64,
    gen_cancel: Arc<AtomicBool>,
    offset: u64,
    body: Option<Body>,
) {
    let spawned = thread::Builder::new()
        .name("octo-http".into())
        .spawn(move || fetch(shared, generation, gen_cancel, offset, body));
    if let Err(e) = spawned {
        log::error!("could not start a fetch thread: {e}");
    }
}

fn fetch(
    shared: Arc<Shared>,
    generation: u64,
    gen_cancel: Arc<AtomicBool>,
    mut offset: u64,
    mut body: Option<Body>,
) {
    let _opts_scope = CancelScope::enter(shared.opts.cancel.clone());
    let _gen_scope = CancelScope::enter(Some(gen_cancel));
    if shared.stale(generation) {
        shared.wake.notify_all();
        return;
    }
    let live = shared.opts.live;
    let mut failures = 0u32;
    let mut chunk = vec![0u8; CHUNK];
    let mut audio = Vec::with_capacity(CHUNK);
    let mut titles = Vec::new();
    let mut broke_at: Option<u64> = None;
    loop {
        if shared.stale(generation) {
            shared.wake.notify_all();
            return;
        }
        let (mut reader, metaint) = match body.take() {
            Some(body) => body,
            None => match shared.open_at(offset) {
                Ok(Opened::Body((mut reader, metaint), skip)) => {
                    if !skip_bytes(&shared, generation, &mut reader, skip, &mut chunk) {
                        if shared.stale(generation) {
                            shared.wake.notify_all();
                            return;
                        }
                        failures += 1;
                        if !backoff(&shared, generation, failures) {
                            return;
                        }
                        continue;
                    }
                    (reader, metaint)
                }
                Ok(Opened::End) => {
                    shared.finish(generation);
                    return;
                }
                Err(failure) if is_final(&failure) => {
                    shared.fail(generation, failure);
                    return;
                }
                Err(failure) => {
                    if shared.stale(generation) {
                        shared.wake.notify_all();
                        return;
                    }
                    log::warn!("stream request failed: {failure}");
                    failures += 1;
                    if !backoff(&shared, generation, failures) {
                        return;
                    }
                    continue;
                }
            },
        };
        let mut icy = metaint.map(IcySplitter::new);
        let (connected, mut given) = (Instant::now(), 0u64);
        loop {
            if !shared.wait_for_room(generation) {
                shared.wake.notify_all();
                return;
            }
            match reader.read(&mut chunk) {
                Ok(0) if live => {
                    if shared.stale(generation) {
                        shared.wake.notify_all();
                        return;
                    }
                    log::warn!("the live stream ended, connecting again");
                    failures += 1;
                    if !backoff(&shared, generation, failures) {
                        return;
                    }
                    break;
                }
                Ok(0) => {
                    shared.finish(generation);
                    return;
                }
                Ok(n) => {
                    let bytes = match &mut icy {
                        Some(icy) => {
                            audio.clear();
                            icy.feed(&chunk[..n], &mut audio, &mut titles);
                            &audio[..]
                        }
                        None => &chunk[..n],
                    };
                    if !shared.append(generation, bytes, &mut titles) {
                        shared.wake.notify_all();
                        return;
                    }
                    if titles.capacity() > MAX_ICY_TITLES * 2 {
                        titles.shrink_to(MAX_ICY_TITLES);
                    }
                    offset += bytes.len() as u64;
                    given += n as u64;
                    if !live || given >= LIVE_GOOD_BYTES || connected.elapsed() >= LIVE_GOOD_TIME {
                        failures = 0;
                    }
                }
                Err(e) if e.kind() == io::ErrorKind::Interrupted => continue,
                Err(_) if shared.stale(generation) => {
                    shared.wake.notify_all();
                    return;
                }
                Err(e) if live => {
                    log::warn!("the live stream broke off: {e}");
                    failures += 1;
                    if !backoff(&shared, generation, failures) {
                        return;
                    }
                    break;
                }
                Err(e) if shared.opts.by_time => {
                    log::warn!("a stream made on the way broke off at {offset}: {e}");
                    shared.fail(generation, Failure::reopen_at_time("the stream broke off"));
                    return;
                }
                Err(e) => {
                    let ranges = shared.lock().ranges;
                    if !ranges && broke_at == Some(offset) {
                        shared.finish(generation);
                        return;
                    }
                    broke_at = Some(offset);
                    log::warn!("stream broke off at {offset}: {e}");
                    failures += 1;
                    if !backoff(&shared, generation, failures) {
                        return;
                    }
                    break;
                }
            }
        }
    }
}

// Reads and drops `skip` bytes. False if the connection broke first.
fn skip_bytes(
    shared: &Shared,
    generation: u64,
    reader: &mut ureq::BodyReader<'static>,
    mut skip: u64,
    chunk: &mut [u8],
) -> bool {
    while skip > 0 {
        if shared.stale(generation) {
            return false;
        }
        let want = (skip as usize).min(chunk.len());
        match reader.read(&mut chunk[..want]) {
            Ok(0) | Err(_) => return false,
            Ok(n) => skip -= n as u64,
        }
    }
    true
}

fn backoff(shared: &Shared, generation: u64, failures: u32) -> bool {
    if shared.stale(generation) {
        shared.wake.notify_all();
        return false;
    }
    let live = shared.opts.live;
    if live && failures > LIVE_RETRIES {
        let gone = "the live stream stopped and did not come back";
        shared.fail(generation, Failure::new(ErrorKind::Network, gone));
        return false;
    }
    if !live && failures > shared.opts.max_retries {
        shared.fail(generation, Failure::new(ErrorKind::Network, "the connection kept failing"));
        return false;
    }
    let wait = if live {
        shared.opts.live_backoff * (1 << (failures - 1))
    } else {
        Duration::from_millis(250u64 << failures.min(4))
    };
    let until = Instant::now() + wait;
    while Instant::now() < until {
        if shared.stale(generation) {
            shared.wake.notify_all();
            return false;
        }
        thread::sleep(Duration::from_millis(20).min(wait));
    }
    !shared.stale(generation)
}

// Asks for the stream from byte `from`, at the stream's own address each
// time: an address a redirect gave before is never asked straight away.
fn request(url: &str, opts: &HttpOptions, from: u64) -> Result<Answer, Failure> {
    let _scope = CancelScope::enter(opts.cancel.clone());
    let extra = if opts.live {
        // A live stream has no ranges; its server may send titles.
        ("Icy-MetaData", "1".to_string())
    } else {
        // Always ask for a range: a server that supports them says so with 206.
        ("Range", format!("bytes={from}-"))
    };
    follow(&opts.agent, url, &opts.headers, &opts.secure_headers, &[extra], None)
        .map(|(response, _)| response)
}

// Redirects followed in a row before the answer counts as a refusal.
const MOST_REDIRECTS: u32 = 10;

/// Asks for `url`, following redirects here rather than in the client, at
/// most MOST_REDIRECTS in a row. `headers` go only to hops on the server of
/// `url` itself (see `same_server`), never to another one a redirect names;
/// `secure` go on top of them, but only to those hops that are https;
/// `extra`, such as the range, goes on every hop. `limit` bounds each hop.
/// Gives the first answer that is not a redirect, and the address that
/// gave it.
pub(crate) fn follow(
    agent: &ureq::Agent,
    url: &str,
    headers: &[(String, String)],
    secure: &[(String, String)],
    extra: &[(&str, String)],
    limit: Option<Duration>,
) -> Result<(Answer, String), Failure> {
    let home = origin(url);
    let mut at = url.to_string();
    let mut hops = 0;
    loop {
        if current_cancelled() {
            return Err(Failure::new(ErrorKind::Network, "cancelled"));
        }
        let mut req = agent.get(at.as_str());
        let own = home.as_ref().zip(origin(&at)).filter(|(home, to)| same_server(home, to));
        if let Some((_, to)) = own {
            for (name, value) in headers {
                req = req.header(name, value);
            }
            // Never over plain http, the address asked for included.
            if to.0 == "https" {
                for (name, value) in secure {
                    req = req.header(name, value);
                }
            }
        }
        for (name, value) in extra {
            req = req.header(*name, value);
        }
        let called = match limit {
            Some(limit) => req.config().timeout_global(Some(limit)).build().call(),
            None => req.call(),
        };
        let response = called.map_err(|e| match e {
            ureq::Error::StatusCode(status) => Failure::http(status),
            other => Failure::new(ErrorKind::Network, other.to_string()),
        })?;
        if !response.status().is_redirection() {
            return Ok((response, at));
        }
        if hops == MOST_REDIRECTS {
            let status = response.status().as_u16();
            return Err(refused_redirect(status, "after too many redirects in a row"));
        }
        at = redirect_target(&at, &response)?;
        hops += 1;
    }
}

// Where a redirect from `from` sends the stream on to, read against `from`
// when it is relative. Only an http or https address is followed.
fn redirect_target(from: &str, response: &Answer) -> Result<String, Failure> {
    let status = response.status().as_u16();
    let location = response.headers().get("location").and_then(|v| v.to_str().ok()).map(str::trim);
    let Some(location) = location.filter(|l| !l.is_empty()) else {
        return Err(refused_redirect(status, "without saying where to"));
    };
    let to = hls::resolve(from, location);
    if !super::is_remote(&to) {
        return Err(refused_redirect(status, "sending the stream away from http"));
    }
    Ok(to)
}

fn retry_after_secs(headers: &ureq::http::HeaderMap) -> Option<u64> {
    headers
        .get("retry-after")
        .and_then(|v| v.to_str().ok())
        .and_then(|v| v.trim().parse::<u64>().ok())
        .filter(|&secs| secs > 0)
}

// A redirect that is not followed: the server's answer, and why.
fn refused_redirect(status: u16, why: &str) -> Failure {
    let message = format!("server answered {status} {why}");
    Failure {
        kind: ErrorKind::Http,
        message,
        status: Some(status),
        retry_after_secs: None,
        reopen: false,
    }
}

// An address's scheme, host and port, as `origin` gives them.
type Origin = (String, String, u16);

// The scheme, host and port of an address, by which a hop is the same
// server or another; the port filled in where the scheme implies it.
fn origin(url: &str) -> Option<Origin> {
    let uri: ureq::http::Uri = url.parse().ok()?;
    let scheme = uri.scheme_str()?.to_ascii_lowercase();
    let implied = match scheme.as_str() {
        "http" => 80,
        "https" => 443,
        _ => return None,
    };
    let host = uri.host()?.to_ascii_lowercase();
    Some((scheme, host, uri.port_u16().unwrap_or(implied)))
}

// Whether a hop at `to` is still the server at `home`: the same origin, or
// the same host moved up from http to https at https's own port 443, the
// one address the apps add for an http server too.
fn same_server(home: &Origin, to: &Origin) -> bool {
    let ((scheme, host, _), (to_scheme, to_host, to_port)) = (home, to);
    let upgraded = scheme == "http" && to_scheme == "https" && *to_port == 443;
    home == to || (upgraded && host == to_host)
}

// Whether a content type is a web page, whatever its case and parameters
// ("text/html; charset=utf-8" is one).
fn is_html(content_type: Option<&str>) -> bool {
    let bare = content_type.and_then(|t| t.split(';').next()).map(str::trim);
    bare.is_some_and(|t| t.eq_ignore_ascii_case("text/html"))
}

// Whether a content type is JSON ("application/json", "text/json", or any
// "+json" type).
fn is_json(content_type: Option<&str>) -> bool {
    let bare = content_type.and_then(|t| t.split(';').next()).map(|t| t.trim().to_ascii_lowercase());
    bare.is_some_and(|t| t == "application/json" || t == "text/json" || t.ends_with("+json"))
}

// The values a header has, trimmed, leaving out any that are not text.
fn header_values<'a>(headers: &'a ureq::http::HeaderMap, name: &str) -> impl Iterator<Item = &'a str> {
    headers.get_all(name).iter().filter_map(|v| v.to_str().ok()).map(str::trim)
}

// Whether a 401 or 403 is a gateway refusing in the server's place, by what
// only gateways send: a web page, a Basic challenge, Cloudflare Access's own
// headers, an address to sign in at, a gateway's session cookie, or, to a
// request that carried a sign-in, anything at all. A JSON answer is the
// server's own, whatever else it carries.
fn refusal_is_sign_in_page(status: u16, headers: &ureq::http::HeaderMap, login_sent: bool) -> bool {
    let media = header_values(headers, "content-type").next();
    if is_json(media) {
        return false;
    }
    let challenge = |c: &str| c.get(..5).is_some_and(|s| s.eq_ignore_ascii_case("basic"));
    let basic = status == 401 && header_values(headers, "www-authenticate").any(challenge);
    let access = headers.contains_key("cf-access-aud") || headers.contains_key("cf-access-domain");
    let sent_on = header_values(headers, "location").any(sign_in_address);
    let mut cookies = header_values(headers, "set-cookie").filter_map(|c| c.split('=').next());
    let cookie = cookies.any(|name| is_gateway_cookie(name.trim()));
    is_html(media) || basic || access || sent_on || cookie || login_sent
}

// Whether a Location sends the request on to a gateway's sign-in: one that
// comes back after it (`rd` and `rm` in the query), an Authentik outpost,
// or Cloudflare Access.
fn sign_in_address(location: &str) -> bool {
    let Ok(uri) = location.parse::<ureq::http::Uri>() else { return false };
    let query = uri.query().unwrap_or_default();
    let names: Vec<&str> = query.split('&').filter_map(|pair| pair.split('=').next()).collect();
    let back = names.contains(&"rd") && names.contains(&"rm");
    let path = uri.path();
    let outpost = path.contains("/outpost.goauthentik.io/") || path.contains("/cdn-cgi/access/");
    let access = uri.host().is_some_and(|h| h.to_ascii_lowercase().ends_with(".cloudflareaccess.com"));
    back || outpost || access
}

// Whether a cookie's name is one a gateway keeps its session in.
fn is_gateway_cookie(name: &str) -> bool {
    name.starts_with("authentik_proxy") || name == "CF_Authorization" || name == "authelia_session"
}

// Whether the first request for `url` carries a sign-in: a header, among
// those `follow` sends there, with a name gateways read one from.
fn sends_login(url: &str, opts: &HttpOptions) -> bool {
    const LOGIN: [&str; 3] = ["Authorization", "CF-Access-Client-Id", "CF-Access-Client-Secret"];
    let secure = origin(url).is_some_and(|(scheme, _, _)| scheme == "https");
    let mut sent = opts.headers.iter().chain(opts.secure_headers.iter().filter(|_| secure));
    sent.any(|(name, _)| LOGIN.iter().any(|login| name.eq_ignore_ascii_case(login)))
}

// A failure that asking again would only repeat: the server said no, a
// sign-in page answered in its place, or it sends another file now.
fn is_final(failure: &Failure) -> bool {
    failure.reopen
        || matches!(failure.kind, ErrorKind::SignInPage | ErrorKind::FileChanged)
        || failure.status.is_some_and(|s| (400..500).contains(&s))
}

// A content type without its parameters, in lowercase.
fn plain_type(content_type: &str) -> String {
    content_type.split(';').next().unwrap_or("").trim().to_ascii_lowercase()
}

// Duration announced by the server, in milliseconds, from X-Octo-Duration-Ms,
// X-Content-Duration (seconds), or X-Octo-Seconds (seconds).
fn header_duration_ms(headers: &ureq::http::HeaderMap) -> Option<u64> {
    if let Some(ms) = header_values(headers, "x-octo-duration-ms")
        .next()
        .and_then(|v| v.parse::<u64>().ok())
        .filter(|&ms| ms > 0)
    {
        return Some(ms);
    }
    for name in ["x-content-duration", "x-octo-seconds"] {
        if let Some(secs) = header_values(headers, name)
            .next()
            .and_then(|v| v.parse::<f64>().ok())
            .filter(|&s| s.is_finite() && s > 0.0)
        {
            let ms = (secs * 1_000.0).round() as u64;
            if ms > 0 {
                return Some(ms);
            }
        }
    }
    None
}

// How many audio bytes a live server puts between its in-stream titles.
fn metaint(response: &ureq::http::Response<ureq::Body>) -> Option<usize> {
    let value = response.headers().get("icy-metaint")?.to_str().ok()?;
    value.trim().parse().ok().filter(|&n| n > 0)
}

// "bytes 100-199/1234" gives 1234.
fn range_total(value: &str) -> Option<u64> {
    value.rsplit('/').next()?.trim().parse().ok()
}

// "bytes 100-199/1234" gives 100.
fn range_start(value: &str) -> Option<u64> {
    let spec = value.trim().strip_prefix("bytes")?.trim();
    spec.split('-').next()?.trim().parse().ok()
}

#[cfg(test)]
mod tests;
