//! Video in desktop calls: the camera captured into a LiveKit video source, and everyone's latest
//! picture kept for the app, which asks for it whenever it draws ([`Pictures::get`]): RGBA,
//! upright, no bigger than the tile it goes in.

use std::{
    collections::HashMap,
    sync::{
        Arc, Mutex, MutexGuard, PoisonError,
        atomic::{AtomicBool, AtomicU64, Ordering},
        mpsc,
    },
    thread,
    time::{Duration, Instant},
};

use livekit::webrtc::{
    desktop_capturer::{
        DesktopCaptureSourceType, DesktopCapturer, DesktopCapturerOptions, DesktopFrame,
    },
    native::yuv_helper,
    prelude::{I420Buffer, VideoBuffer, VideoFrame, VideoRotation},
    video_frame::{BoxVideoBuffer, VideoFormatType, native::VideoFrameBufferExt},
    video_source::native::NativeVideoSource,
};
use nokhwa::{
    Camera,
    utils::{
        ApiBackend, CameraFormat, CameraIndex, FrameFormat, RequestedFormat, RequestedFormatType,
    },
};

/// The key of our own camera's picture.
pub const OWN: &str = "";

/// What the camera is asked for: VGA at 30 frames a second, uncompressed.
const WIDTH: u32 = 640;
const HEIGHT: u32 = 480;
const FPS: u32 = 30;

/// A picture for the app: RGBA (8 bits each), upright.
#[derive(Debug, Clone)]
pub struct Picture {
    /// Grows with every new picture under its key.
    pub serial: u64,
    pub width: u32,
    pub height: u32,
    pub rgba: Vec<u8>,
}

struct Latest {
    serial: u64,
    buffer: BoxVideoBuffer,
    rotation: VideoRotation,
    at: Instant,
}

#[derive(Default)]
struct Store {
    latest: Mutex<HashMap<String, Latest>>,
    /// One count for every key: a tile that switches keys (a camera to a shared screen) still
    /// sees the new pictures as newer.
    serial: AtomicU64,
}

/// Everyone's latest picture, by key (a participant's identity and what it shows, [`OWN`] for
/// ours).
#[derive(Clone, Default)]
pub struct Pictures(Arc<Store>);

impl Pictures {
    fn lock(&self) -> MutexGuard<'_, HashMap<String, Latest>> {
        self.0.latest.lock().unwrap_or_else(PoisonError::into_inner)
    }

    pub fn put(&self, key: &str, buffer: BoxVideoBuffer, rotation: VideoRotation) {
        let serial = self.0.serial.fetch_add(1, Ordering::Relaxed) + 1;
        self.lock().insert(
            key.to_owned(),
            Latest {
                serial,
                buffer,
                rotation,
                at: Instant::now(),
            },
        );
    }

    pub fn remove(&self, key: &str) {
        self.lock().remove(key);
    }

    pub fn clear(&self) {
        self.lock().clear();
    }

    /// How long ago `key`'s latest picture came, if there's one.
    pub fn age(&self, key: &str) -> Option<Duration> {
        self.lock().get(key).map(|latest| latest.at.elapsed())
    }

    /// The picture of the first of `keys` there is one for, if it's newer than `after`, scaled
    /// down (never up) to fit `max_width` × `max_height`.
    pub fn get(
        &self,
        keys: &[&str],
        after: u64,
        max_width: u32,
        max_height: u32,
    ) -> Option<Picture> {
        // Converted outside the lock: a copy of the planes first.
        let (serial, mut i420, rotation) = {
            let pictures = self.lock();
            let latest = keys
                .iter()
                .find_map(|key| pictures.get(*key))
                .filter(|latest| latest.serial > after)?;
            (
                latest.serial,
                to_i420(latest.buffer.as_ref())?,
                latest.rotation,
            )
        };
        // Fitted as it will show (turned a quarter: width and height swap).
        let quarter = matches!(
            rotation,
            VideoRotation::VideoRotation90 | VideoRotation::VideoRotation270
        );
        let (shown_w, shown_h) = if quarter {
            (i420.height(), i420.width())
        } else {
            (i420.width(), i420.height())
        };
        let scale = (f64::from(max_width.max(2)) / f64::from(shown_w))
            .min(f64::from(max_height.max(2)) / f64::from(shown_h))
            .min(1.0);
        if scale < 1.0 {
            // Even sizes, as I420's half-size colour planes want.
            let w = ((f64::from(i420.width()) * scale) as i32).max(2) & !1;
            let h = ((f64::from(i420.height()) * scale) as i32).max(2) & !1;
            i420 = i420.scale(w, h);
        }
        let (width, height) = (i420.width(), i420.height());
        let mut rgba = vec![0u8; (width * height * 4) as usize];
        // libyuv's "ABGR" is R, G, B, A in memory.
        i420.to_argb(
            VideoFormatType::ABGR,
            &mut rgba,
            width * 4,
            width as i32,
            height as i32,
        );
        let (rgba, width, height) = rotate(rgba, width, height, rotation);
        Some(Picture {
            serial,
            width,
            height,
            rgba,
        })
    }
}

/// Any decoded picture as I420 (what scaling and conversion take).
fn to_i420(buffer: &dyn VideoBuffer) -> Option<I420Buffer> {
    if let Some(b) = buffer.as_i420() {
        return Some(b.to_i420());
    }
    if let Some(b) = buffer.as_nv12() {
        return Some(b.to_i420());
    }
    if let Some(b) = buffer.as_i420a() {
        return Some(b.to_i420());
    }
    if let Some(b) = buffer.as_i422() {
        return Some(b.to_i420());
    }
    if let Some(b) = buffer.as_i444() {
        return Some(b.to_i420());
    }
    buffer.as_i010().map(VideoFrameBufferExt::to_i420)
}

/// Turns an RGBA picture clockwise by `rotation`.
fn rotate(rgba: Vec<u8>, width: u32, height: u32, rotation: VideoRotation) -> (Vec<u8>, u32, u32) {
    let (w, h) = (width as usize, height as usize);
    let pixel = |x: usize, y: usize| {
        let i = (y * w + x) * 4;
        [rgba[i], rgba[i + 1], rgba[i + 2], rgba[i + 3]]
    };
    match rotation {
        VideoRotation::VideoRotation0 => (rgba, width, height),
        VideoRotation::VideoRotation180 => {
            let mut out = Vec::with_capacity(rgba.len());
            for y in (0..h).rev() {
                for x in (0..w).rev() {
                    out.extend_from_slice(&pixel(x, y));
                }
            }
            (out, width, height)
        }
        VideoRotation::VideoRotation90 => {
            // The new row y is the old column y, read bottom-up.
            let mut out = Vec::with_capacity(rgba.len());
            for x in 0..w {
                for y in (0..h).rev() {
                    out.extend_from_slice(&pixel(x, y));
                }
            }
            (out, height, width)
        }
        VideoRotation::VideoRotation270 => {
            let mut out = Vec::with_capacity(rgba.len());
            for x in (0..w).rev() {
                for y in 0..h {
                    out.extend_from_slice(&pixel(x, y));
                }
            }
            (out, height, width)
        }
    }
}

/// The camera on a thread of its own, until dropped: each picture to a sink.
pub struct CameraCapture {
    stop: Arc<AtomicBool>,
    thread: Option<thread::JoinHandle<()>>,
}

impl CameraCapture {
    /// How many cameras there are.
    pub fn count() -> usize {
        nokhwa::query(ApiBackend::Auto).map_or(0, |cameras| cameras.len())
    }

    /// Opens the first camera (see [`Self::start_at`]).
    pub fn start(sink: impl FnMut(I420Buffer, Duration) + Send + 'static) -> Result<Self, String> {
        Self::start_at(0, sink)
    }

    /// Opens camera `index` (of [`Self::count`]); `sink` gets each picture as I420, with when it
    /// was taken (since the camera started), on the camera's thread.
    pub fn start_at(
        index: usize,
        mut sink: impl FnMut(I420Buffer, Duration) + Send + 'static,
    ) -> Result<Self, String> {
        let stop = Arc::new(AtomicBool::new(false));
        let (ready_tx, ready_rx) = mpsc::channel::<Result<(), String>>();
        let stopped = stop.clone();
        let thread = thread::Builder::new()
            .name("estuary-camera".into())
            .spawn(move || {
                let mut camera = match open_camera(index) {
                    Ok(camera) => {
                        let _ = ready_tx.send(Ok(()));
                        camera
                    }
                    Err(e) => {
                        let _ = ready_tx.send(Err(e));
                        return;
                    }
                };
                let started = Instant::now();
                while !stopped.load(Ordering::Relaxed) {
                    let Ok(frame) = camera.frame() else {
                        thread::sleep(Duration::from_millis(10));
                        continue;
                    };
                    let resolution = frame.resolution();
                    if let Some(i420) = camera_to_i420(
                        frame.buffer(),
                        frame.source_frame_format(),
                        resolution.width(),
                        resolution.height(),
                    ) {
                        sink(i420, started.elapsed());
                    }
                }
                let _ = camera.stop_stream();
            })
            .map_err(|e| format!("cannot start the camera thread: {e}"))?;
        match ready_rx.recv() {
            Ok(Ok(())) => Ok(Self {
                stop,
                thread: Some(thread),
            }),
            Ok(Err(e)) => Err(e),
            Err(_) => Err("the camera thread stopped".to_owned()),
        }
    }
}

impl Drop for CameraCapture {
    fn drop(&mut self) {
        self.stop.store(true, Ordering::Relaxed);
        if let Some(thread) = self.thread.take() {
            let _ = thread.join();
        }
    }
}

/// A sink for [`CameraCapture`] or [`ScreenCapture`] that sends the pictures to a LiveKit video
/// source, and (`preview`) shows them as ours ([`OWN`]).
pub(crate) fn into_source(
    source: NativeVideoSource,
    preview: Option<Pictures>,
) -> impl FnMut(I420Buffer, Duration) + Send + 'static {
    move |buffer, at| {
        let frame = VideoFrame {
            rotation: VideoRotation::VideoRotation0,
            timestamp_us: at.as_micros() as i64,
            frame_metadata: None,
            buffer,
        };
        source.capture_frame(&frame);
        if let Some(pictures) = &preview {
            pictures.put(OWN, Box::new(frame.buffer), VideoRotation::VideoRotation0);
        }
    }
}

/// A screen or window that can be shared.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ShareSource {
    pub id: u64,
    /// The window's title; empty for a screen.
    pub title: String,
    pub window: bool,
}

/// A shared screen or window on a thread of its own, until dropped: a picture every so often to
/// a sink.
pub struct ScreenCapture {
    stop: Arc<AtomicBool>,
    thread: Option<thread::JoinHandle<()>>,
}

impl ScreenCapture {
    /// The screens, then the windows, that can be shared.
    pub fn sources() -> Vec<ShareSource> {
        let mut sources = Vec::new();
        for (kind, window) in [
            (DesktopCaptureSourceType::Screen, false),
            (DesktopCaptureSourceType::Window, true),
        ] {
            if let Some(capturer) = DesktopCapturer::new(DesktopCapturerOptions::new(kind)) {
                sources.extend(
                    capturer
                        .get_source_list()
                        .into_iter()
                        .map(|source| ShareSource {
                            id: source.id(),
                            title: if window {
                                source.title()
                            } else {
                                String::new()
                            },
                            window,
                        }),
                );
            }
        }
        sources
    }

    /// Shares `source` at about `fps` pictures a second, scaled down to at most `max_side` pixels
    /// on its long side; `sink` gets each picture as I420 on the capture's thread.
    pub fn start(
        source: &ShareSource,
        fps: u32,
        max_side: u32,
        sink: impl FnMut(I420Buffer, Duration) + Send + 'static,
    ) -> Result<Self, String> {
        let stop = Arc::new(AtomicBool::new(false));
        let (ready_tx, ready_rx) = mpsc::channel::<Result<(), String>>();
        let stopped = stop.clone();
        let wanted = source.clone();
        let thread = thread::Builder::new()
            .name("estuary-screen".into())
            .spawn(move || {
                let kind = if wanted.window {
                    DesktopCaptureSourceType::Window
                } else {
                    DesktopCaptureSourceType::Screen
                };
                let mut options = DesktopCapturerOptions::new(kind);
                options.set_include_cursor(true);
                let Some(mut capturer) = DesktopCapturer::new(options) else {
                    let _ = ready_tx.send(Err("the screen can't be captured".to_owned()));
                    return;
                };
                let Some(chosen) = capturer
                    .get_source_list()
                    .into_iter()
                    .find(|s| s.id() == wanted.id)
                else {
                    let _ = ready_tx.send(Err("that screen or window is gone".to_owned()));
                    return;
                };
                let started = Instant::now();
                let sink = Arc::new(Mutex::new(sink));
                let feed = sink.clone();
                capturer.start_capture(Some(chosen), move |result| {
                    let Ok(frame) = result else {
                        return;
                    };
                    if let Some(i420) = screen_to_i420(&frame, max_side) {
                        let mut sink = feed.lock().unwrap_or_else(PoisonError::into_inner);
                        sink(i420, started.elapsed());
                    }
                });
                let _ = ready_tx.send(Ok(()));
                let pause = Duration::from_millis(1000 / u64::from(fps.max(1)));
                while !stopped.load(Ordering::Relaxed) {
                    capturer.capture_frame();
                    thread::sleep(pause);
                }
            })
            .map_err(|e| format!("cannot start the screen capture: {e}"))?;
        match ready_rx.recv() {
            Ok(Ok(())) => Ok(Self {
                stop,
                thread: Some(thread),
            }),
            Ok(Err(e)) => Err(e),
            Err(_) => Err("the screen capture stopped".to_owned()),
        }
    }
}

impl Drop for ScreenCapture {
    fn drop(&mut self) {
        self.stop.store(true, Ordering::Relaxed);
        if let Some(thread) = self.thread.take() {
            let _ = thread.join();
        }
    }
}

/// A captured screen (32-bit BGRA, libyuv's "ARGB") as I420, scaled to fit `max_side`.
fn screen_to_i420(frame: &DesktopFrame, max_side: u32) -> Option<I420Buffer> {
    let (width, height) = (frame.width(), frame.height());
    if width < 2 || height < 2 {
        return None;
    }
    let (w, h) = (width & !1, height & !1);
    let data = frame.data();
    if data.len() < frame.stride() as usize * h as usize {
        return None;
    }
    let mut i420 = I420Buffer::new(w as u32, h as u32);
    let (stride_y, stride_u, stride_v) = i420.strides();
    let (y, u, v) = i420.data_mut();
    yuv_helper::argb_to_i420(
        data,
        frame.stride(),
        y,
        stride_y,
        u,
        stride_u,
        v,
        stride_v,
        w,
        h,
    );
    let long = w.max(h) as u32;
    if long > max_side {
        let scale = f64::from(max_side) / f64::from(long);
        let sw = ((f64::from(w) * scale) as i32).max(2) & !1;
        let sh = ((f64::from(h) * scale) as i32).max(2) & !1;
        i420 = i420.scale(sw, sh);
    }
    Some(i420)
}

/// The resolution the camera is asked for (the video source's).
pub const CAMERA_RESOLUTION: (u32, u32) = (WIDTH, HEIGHT);

fn open_camera(index: usize) -> Result<Camera, String> {
    let which = nokhwa::query(ApiBackend::Auto)
        .ok()
        .and_then(|cameras| cameras.get(index).map(|info| info.index().clone()))
        .unwrap_or(CameraIndex::Index(index as u32));
    // Uncompressed formats only: JPEG frames would need a decoder.
    let formats = [
        FrameFormat::NV12,
        FrameFormat::YUYV,
        FrameFormat::RAWRGB,
        FrameFormat::RAWBGR,
        FrameFormat::GRAY,
    ];
    let requested = RequestedFormat::with_formats(
        RequestedFormatType::Closest(CameraFormat::new_from(
            WIDTH,
            HEIGHT,
            FrameFormat::NV12,
            FPS,
        )),
        &formats,
    );
    let mut camera =
        Camera::new(which, requested).map_err(|e| format!("there's no camera to use: {e}"))?;
    camera
        .open_stream()
        .map_err(|e| format!("the camera can't start: {e}"))?;
    Ok(camera)
}

/// A camera frame as I420.
fn camera_to_i420(data: &[u8], format: FrameFormat, width: u32, height: u32) -> Option<I420Buffer> {
    if width < 2 || height < 2 {
        return None;
    }
    // I420 wants even sizes: an odd last row or column is left out.
    let (w, h) = (width & !1, height & !1);
    let mut i420 = I420Buffer::new(w, h);
    let (stride_y, stride_u, stride_v) = i420.strides();
    let (y, u, v) = i420.data_mut();
    let (pw, ph) = (width as usize, height as usize);
    match format {
        FrameFormat::NV12 => {
            let luma = pw * ph;
            if data.len() < luma + luma / 2 {
                return None;
            }
            yuv_helper::nv12_to_i420(
                &data[..luma],
                width,
                &data[luma..],
                width,
                y,
                stride_y,
                u,
                stride_u,
                v,
                stride_v,
                w as i32,
                h as i32,
            );
        }
        FrameFormat::YUYV => {
            // Y0 U Y1 V for each two pixels; colour from every other row.
            if data.len() < pw * ph * 2 {
                return None;
            }
            for row in 0..h as usize {
                let src = &data[row * pw * 2..];
                let dst = &mut y[row * stride_y as usize..];
                for x in 0..w as usize {
                    dst[x] = src[x * 2];
                }
                if row % 2 == 0 {
                    let (cu, cv) = (
                        &mut u[(row / 2) * stride_u as usize..],
                        &mut v[(row / 2) * stride_v as usize..],
                    );
                    for x in 0..(w as usize / 2) {
                        cu[x] = src[x * 4 + 1];
                        cv[x] = src[x * 4 + 3];
                    }
                }
            }
        }
        FrameFormat::RAWRGB | FrameFormat::RAWBGR => {
            if data.len() < pw * ph * 3 {
                return None;
            }
            let bgr = format == FrameFormat::RAWBGR;
            let mut rgba = vec![255u8; (w * h * 4) as usize];
            for row in 0..h as usize {
                for x in 0..w as usize {
                    let s = (row * pw + x) * 3;
                    let d = (row * w as usize + x) * 4;
                    let (r, g, b) = if bgr {
                        (data[s + 2], data[s + 1], data[s])
                    } else {
                        (data[s], data[s + 1], data[s + 2])
                    };
                    rgba[d..d + 3].copy_from_slice(&[r, g, b]);
                }
            }
            yuv_helper::abgr_to_i420(
                &rgba,
                w * 4,
                y,
                stride_y,
                u,
                stride_u,
                v,
                stride_v,
                w as i32,
                h as i32,
            );
        }
        FrameFormat::GRAY => {
            if data.len() < pw * ph {
                return None;
            }
            for row in 0..h as usize {
                y[row * stride_y as usize..][..w as usize]
                    .copy_from_slice(&data[row * pw..][..w as usize]);
            }
            u.fill(128);
            v.fill(128);
        }
        FrameFormat::MJPEG => return None,
    }
    Some(i420)
}

#[cfg(test)]
mod tests {
    use super::*;

    /// A 2 × 1 picture (red, green) turned a quarter clockwise is 1 × 2: red on top.
    #[test]
    fn rotates_clockwise() {
        let red = [255, 0, 0, 255];
        let green = [0, 255, 0, 255];
        let picture = [red, green].concat();
        let (out, w, h) = rotate(picture.clone(), 2, 1, VideoRotation::VideoRotation90);
        assert_eq!((w, h), (1, 2));
        assert_eq!(out, [red, green].concat());
        let (out, w, h) = rotate(picture.clone(), 2, 1, VideoRotation::VideoRotation270);
        assert_eq!((w, h), (1, 2));
        assert_eq!(out, [green, red].concat());
        let (out, _, _) = rotate(picture, 2, 1, VideoRotation::VideoRotation180);
        assert_eq!(out, [green, red].concat());
    }

    /// Pictures come scaled to fit, once per new picture, newer across keys.
    #[test]
    fn pictures_fit_and_count() {
        let pictures = Pictures::default();
        pictures.put(
            "a",
            Box::new(I420Buffer::new_black(640, 480)),
            VideoRotation::VideoRotation0,
        );
        let first = pictures.get(&["a"], 0, 320, 320).expect("a picture");
        assert_eq!((first.width, first.height), (320, 240));
        assert_eq!(first.rgba.len(), 320 * 240 * 4);
        assert!(
            pictures.get(&["a"], first.serial, 320, 320).is_none(),
            "nothing newer"
        );
        pictures.put(
            "a#screen",
            Box::new(I420Buffer::new_black(64, 48)),
            VideoRotation::VideoRotation90,
        );
        let screen = pictures
            .get(&["a#screen", "a"], first.serial, 1000, 1000)
            .expect("the screen, newer");
        assert_eq!(
            (screen.width, screen.height),
            (48, 64),
            "turned, never scaled up"
        );
    }

    /// YUYV: luma from every other byte, colour from every other row.
    #[test]
    fn converts_yuyv() {
        // 2 × 2: Y0 U Y1 V per row.
        let data = [10, 100, 20, 200, 30, 110, 40, 210];
        let i420 = camera_to_i420(&data, FrameFormat::YUYV, 2, 2).expect("converted");
        let (y, u, v) = i420.data();
        let (sy, _, _) = i420.strides();
        assert_eq!(
            [y[0], y[1], y[sy as usize], y[sy as usize + 1]],
            [10, 20, 30, 40]
        );
        assert_eq!((u[0], v[0]), (100, 200));
    }

    /// Lists what can be shared and captures the first screen for a moment, scaled down
    /// (`cargo test -- --ignored`; sizes only, nothing kept).
    #[test]
    #[ignore = "needs a display"]
    fn screen_captures() {
        let sources = ScreenCapture::sources();
        let screen = sources.iter().find(|s| !s.window).expect("a screen");
        let sizes = Arc::new(Mutex::new(Vec::new()));
        let seen = sizes.clone();
        let capture = ScreenCapture::start(screen, 10, 640, move |i420, _| {
            seen.lock().unwrap().push((i420.width(), i420.height()));
        })
        .expect("captures");
        thread::sleep(Duration::from_millis(1200));
        drop(capture);
        let sizes = sizes.lock().unwrap();
        assert!(sizes.len() >= 3, "pictures came: {}", sizes.len());
        assert!(
            sizes
                .iter()
                .all(|&(w, h)| w.max(h) <= 640 && w > 0 && h > 0)
        );
        eprintln!(
            "{} sources ({} screens); {} pictures of {:?}",
            sources.len(),
            sources.iter().filter(|s| !s.window).count(),
            sizes.len(),
            sizes[0]
        );
    }

    /// Opens this computer's first camera and gets pictures from it (`cargo test -- --ignored`).
    #[test]
    #[ignore = "needs a camera"]
    fn camera_opens() {
        let pictures = Pictures::default();
        // Making a video source starts a task on the runtime (as in a call, on the core's).
        let runtime = tokio::runtime::Builder::new_current_thread()
            .build()
            .expect("a runtime");
        let source = {
            let _inside = runtime.enter();
            NativeVideoSource::default()
        };
        let capture =
            CameraCapture::start(into_source(source, Some(pictures.clone()))).expect("a camera");
        thread::sleep(Duration::from_millis(1500));
        let own = pictures.get(&[OWN], 0, 640, 480).expect("pictures came");
        assert!(own.width > 0 && own.height > 0);
        drop(capture);
        assert!(pictures.age(OWN).is_some());
    }
}
