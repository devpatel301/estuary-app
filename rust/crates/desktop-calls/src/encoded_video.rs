//! Video for calls that carry it as H.264 access units (WhatsApp's): what comes in is decoded on a
//! thread of its own into [`Pictures`] (each participant with a decoder of their own), and our
//! camera or a shared screen is encoded and handed to the call. The pictures are shown like a
//! Matrix call's ([`EncodedVideo::picture`]).

use std::{
    collections::HashMap,
    sync::{
        Arc, Mutex, MutexGuard, PoisonError,
        atomic::{AtomicBool, AtomicUsize, Ordering},
        mpsc,
    },
    thread,
    time::{Duration, Instant},
};

use livekit::webrtc::prelude::{I420Buffer, VideoBuffer, VideoRotation};

use crate::{
    h264::{H264Decoder, H264Encoder},
    video::{CameraCapture, OWN, Picture, Pictures, ScreenCapture, ShareSource},
};

/// The camera as WhatsApp's apps send it: 15 pictures a second, 600 kbit/s.
const CAMERA_FPS: f32 = 15.0;
const CAMERA_BITRATE: u32 = 600_000;

/// A shared screen: up to 1280 pixels on its long side, 10 pictures a second, 1.2 Mbit/s.
const SCREEN_FPS: u32 = 10;
const SCREEN_MAX_SIDE: u32 = 1280;
const SCREEN_BITRATE: u32 = 1_200_000;

/// A keyframe every two seconds, besides those asked for.
const KEYFRAME_SECONDS: f32 = 2.0;

/// Asking the other side for a keyframe, at most this often.
const KEYFRAME_ASK_GAP: Duration = Duration::from_millis(500);

/// Hands an encoded picture to the call: the access unit and when it was captured; `false` when
/// it was dropped (the next one is then a keyframe).
pub type SendPicture = Box<dyn FnMut(&[u8], Duration) -> bool + Send>;

struct Incoming {
    key: String,
    data: Vec<u8>,
    rotation: VideoRotation,
}

/// What's being sent: held only to keep it going (dropping it stops it).
enum Sending {
    Camera(#[allow(dead_code)] CameraCapture),
    Screen(#[allow(dead_code)] ScreenCapture),
}

/// A call's video in and out (stopped when dropped).
pub struct EncodedVideo {
    pictures: Pictures,
    incoming: Option<mpsc::SyncSender<Incoming>>,
    decoding: Option<thread::JoinHandle<()>>,
    sending: Mutex<Option<Sending>>,
    /// The other side asked for a keyframe.
    keyframe: Arc<AtomicBool>,
    /// Which camera sends (of [`CameraCapture::count`]).
    camera: AtomicUsize,
}

fn lock<T>(mutex: &Mutex<T>) -> MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(PoisonError::into_inner)
}

impl EncodedVideo {
    /// Starts decoding; `ask_keyframe` asks the other side for a keyframe (a picture didn't
    /// decode), from the decoding thread.
    pub fn new(ask_keyframe: impl Fn() + Send + 'static) -> Result<Self, String> {
        let pictures = Pictures::default();
        let (incoming, queue) = mpsc::sync_channel::<Incoming>(60);
        let shown = pictures.clone();
        let decoding = thread::Builder::new()
            .name("estuary-video-decode".into())
            .spawn(move || decode(&queue, &shown, &ask_keyframe))
            .map_err(|e| format!("cannot start decoding video: {e}"))?;
        Ok(Self {
            pictures,
            incoming: Some(incoming),
            decoding: Some(decoding),
            sending: Mutex::new(None),
            keyframe: Arc::new(AtomicBool::new(true)),
            camera: AtomicUsize::new(0),
        })
    }

    /// One access unit from `key` (a participant, or one key for the other person), to be turned
    /// clockwise by `quarter_turns`.
    pub fn receive(&self, key: &str, data: Vec<u8>, quarter_turns: u8) {
        let rotation = match quarter_turns % 4 {
            1 => VideoRotation::VideoRotation90,
            2 => VideoRotation::VideoRotation180,
            3 => VideoRotation::VideoRotation270,
            _ => VideoRotation::VideoRotation0,
        };
        if let Some(incoming) = &self.incoming {
            // A full queue drops the picture; the decoder asks for a keyframe when it notices.
            let _ = incoming.try_send(Incoming {
                key: key.to_owned(),
                data,
                rotation,
            });
        }
    }

    /// `key` left: its picture goes.
    pub fn forget(&self, key: &str) {
        self.pictures.remove(key);
    }

    /// The other side lost pictures: the next one we send is a keyframe.
    pub fn keyframe_needed(&self) {
        self.keyframe.store(true, Ordering::Relaxed);
    }

    /// Sends the camera (and shows it as ours, [`OWN`]), instead of whatever was sent.
    pub fn send_camera(&self, send: SendPicture) -> Result<(), String> {
        self.stop_sending();
        let sink = encoder_sink(
            send,
            self.keyframe.clone(),
            Some(self.pictures.clone()),
            CAMERA_FPS,
            CAMERA_BITRATE,
            false,
        );
        let capture = CameraCapture::start_at(self.camera.load(Ordering::Relaxed), sink)?;
        *lock(&self.sending) = Some(Sending::Camera(capture));
        Ok(())
    }

    /// Switches to the next camera while the camera is sent and there are several; `false` when
    /// nothing changed.
    pub fn flip_camera(&self, send: SendPicture) -> Result<bool, String> {
        if !matches!(*lock(&self.sending), Some(Sending::Camera(_))) {
            return Ok(false);
        }
        let count = CameraCapture::count();
        if count < 2 {
            return Ok(false);
        }
        let next = (self.camera.load(Ordering::Relaxed) + 1) % count;
        self.camera.store(next, Ordering::Relaxed);
        self.send_camera(send)?;
        Ok(true)
    }

    /// Sends `source` (a screen or a window), instead of whatever was sent; not shown back to us.
    pub fn send_screen(&self, source: &ShareSource, send: SendPicture) -> Result<(), String> {
        self.stop_sending();
        let sink = encoder_sink(
            send,
            self.keyframe.clone(),
            None,
            SCREEN_FPS as f32,
            SCREEN_BITRATE,
            true,
        );
        let capture = ScreenCapture::start(source, SCREEN_FPS, SCREEN_MAX_SIDE, sink)?;
        *lock(&self.sending) = Some(Sending::Screen(capture));
        Ok(())
    }

    /// Stops sending pictures.
    pub fn stop_sending(&self) {
        let stopped = lock(&self.sending).take();
        if let Some(Sending::Camera(_)) = &stopped {
            drop(stopped);
            self.pictures.remove(OWN);
        } else {
            drop(stopped);
        }
    }

    /// `key`'s latest picture ([`OWN`]: our camera) if newer than `after`, fitted into
    /// `max_width` × `max_height`.
    pub fn picture(
        &self,
        key: &str,
        after: u64,
        max_width: u32,
        max_height: u32,
    ) -> Option<Picture> {
        self.pictures.get(&[key], after, max_width, max_height)
    }

    /// How long ago `key`'s latest picture came.
    pub fn age(&self, key: &str) -> Option<Duration> {
        self.pictures.age(key)
    }
}

impl Drop for EncodedVideo {
    fn drop(&mut self) {
        self.stop_sending();
        drop(self.incoming.take());
        if let Some(decoding) = self.decoding.take() {
            let _ = decoding.join();
        }
        self.pictures.clear();
    }
}

/// The decoding thread: one decoder per key, until the queue closes.
fn decode(queue: &mpsc::Receiver<Incoming>, pictures: &Pictures, ask_keyframe: &impl Fn()) {
    let mut decoders: HashMap<String, H264Decoder> = HashMap::new();
    let mut last_ask: Option<Instant> = None;
    let ask = |last_ask: &mut Option<Instant>| {
        if last_ask.is_none_or(|at| at.elapsed() >= KEYFRAME_ASK_GAP) {
            *last_ask = Some(Instant::now());
            ask_keyframe();
        }
    };
    while let Ok(picture) = queue.recv() {
        let decoder = match decoders.entry(picture.key.clone()) {
            std::collections::hash_map::Entry::Occupied(entry) => entry.into_mut(),
            std::collections::hash_map::Entry::Vacant(entry) => match H264Decoder::new() {
                Some(decoder) => entry.insert(decoder),
                None => continue,
            },
        };
        match decoder.decode(&picture.data) {
            Some(decoded) => {
                for i420 in decoded {
                    pictures.put(&picture.key, Box::new(i420), picture.rotation);
                }
            }
            None => ask(&mut last_ask),
        }
    }
}

/// A capture sink that encodes at most `fps` pictures a second and hands them to `send`; the
/// first, those asked for, and every [`KEYFRAME_SECONDS`] are keyframes. `preview`: also shows them
/// as ours.
fn encoder_sink(
    mut send: SendPicture,
    keyframe: Arc<AtomicBool>,
    preview: Option<Pictures>,
    fps: f32,
    bitrate: u32,
    screen: bool,
) -> impl FnMut(I420Buffer, Duration) + Send + 'static {
    let gap = Duration::from_secs_f32(1.0 / fps);
    let mut last: Option<Duration> = None;
    let mut encoder: Option<H264Encoder> = None;
    keyframe.store(true, Ordering::Relaxed);
    move |picture, at| {
        if last.is_some_and(|last| at.saturating_sub(last) < gap.mul_f32(0.9)) {
            return;
        }
        last = Some(at);
        let size = (picture.width(), picture.height());
        if encoder.as_ref().is_none_or(|e| e.size() != size) {
            let interval = (fps * KEYFRAME_SECONDS).round() as u32;
            encoder = H264Encoder::new(size.0, size.1, fps, bitrate, interval, screen);
            keyframe.store(true, Ordering::Relaxed);
        }
        if let Some(encoder) = encoder.as_mut() {
            let wanted = keyframe.swap(false, Ordering::Relaxed);
            if let Some(encoded) = encoder.encode(&picture, at.as_millis() as i64, wanted) {
                if !send(&encoded.data, at) {
                    keyframe.store(true, Ordering::Relaxed);
                }
            } else if wanted {
                keyframe.store(true, Ordering::Relaxed);
            }
        }
        if let Some(pictures) = &preview {
            pictures.put(OWN, Box::new(picture), VideoRotation::VideoRotation0);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Encoded pictures sent through it come out as pictures under their key, turned.
    #[test]
    fn received_pictures_show() {
        let video = EncodedVideo::new(|| {}).expect("starts");
        let mut encoder = H264Encoder::new(64, 48, 15.0, 100_000, 0, false).expect("an encoder");
        let mut picture = I420Buffer::new(64, 48);
        {
            let (y, u, v) = picture.data_mut();
            y.fill(200);
            u.fill(128);
            v.fill(128);
        }
        for i in 0..3 {
            let encoded = encoder.encode(&picture, i * 66, i == 0).expect("encoded");
            video.receive("them", encoded.data, 1);
        }
        let deadline = Instant::now() + Duration::from_secs(3);
        let shown = loop {
            if let Some(shown) = video.picture("them", 0, 100, 100) {
                break shown;
            }
            assert!(Instant::now() < deadline, "no picture decoded");
            thread::sleep(Duration::from_millis(20));
        };
        assert_eq!((shown.width, shown.height), (48, 64), "turned a quarter");
        assert!(video.age("them").is_some());
        assert!(video.picture("nobody", 0, 100, 100).is_none());
    }
}
