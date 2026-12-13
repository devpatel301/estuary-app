//! The computer's microphone and speakers for calls whose media isn't WebRTC's (WhatsApp's):
//! cpal streams on the default devices, with WebRTC's audio processing in between (echo
//! cancelling against what the speakers play, noise suppression, gain control, a high-pass
//! filter) on 10 ms frames. The call side is 16 kHz mono 16-bit, WhatsApp's own.

use std::{
    collections::VecDeque,
    sync::{
        Arc, Mutex, MutexGuard, PoisonError,
        atomic::{AtomicBool, AtomicU64, Ordering},
        mpsc,
    },
    thread,
};

use cpal::{
    FromSample, Sample, SampleFormat, SizedSample, StreamConfig,
    traits::{DeviceTrait, HostTrait, StreamTrait},
};
use livekit::webrtc::native::{apm::AudioProcessingModule, audio_resampler::AudioResampler};

/// The call side's sample rate.
pub const RATE: u32 = 16_000;

/// 10 ms at [`RATE`]: the frame the audio processing works on.
const FRAME: usize = (RATE / 100) as usize;

/// Sound kept back before playing starts, and again after running dry: the other side's packets
/// come every 60 ms, unevenly.
const PREBUFFER: usize = FRAME * 10;

/// The most sound kept waiting: past this the oldest goes, so playback doesn't lag behind.
const MAX_QUEUED: usize = FRAME * 40;

/// Sound waiting to play, at [`RATE`].
#[derive(Default)]
struct Playback {
    queue: VecDeque<i16>,
    /// Playing (not waiting for [`PREBUFFER`]).
    started: bool,
}

/// How the sound went, for the log (counts and levels only, no sound).
#[derive(Default)]
struct Counters {
    mic_frames: AtomicU64,
    /// The loudest microphone sample as recorded, and as sent (after the audio processing).
    mic_peak_in: AtomicU64,
    mic_peak_out: AtomicU64,
    /// Samples handed in to play.
    received: AtomicU64,
    /// 10 ms frames the speakers took: with the call's sound, and silent ones.
    played_frames: AtomicU64,
    silent_frames: AtomicU64,
    /// Times playback ran dry.
    underruns: AtomicU64,
    /// Errors the microphone's and speakers' streams reported, and the first one's text.
    errors: AtomicU64,
    first_error: Mutex<Option<String>>,
    /// The devices' formats ("48000 Hz × 2, F32").
    formats: Mutex<String>,
}

impl Counters {
    fn error(&self, error: &cpal::Error) {
        if self.errors.fetch_add(1, Ordering::Relaxed) == 0 {
            *lock(&self.first_error) = Some(error.to_string());
        }
    }
}

/// A summary of [`Counters`].
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct DeviceAudioStats {
    pub mic_frames: u64,
    pub mic_peak_in: u64,
    pub mic_peak_out: u64,
    pub received_samples: u64,
    pub played_frames: u64,
    pub silent_frames: u64,
    pub underruns: u64,
    pub errors: u64,
    pub first_error: Option<String>,
    pub formats: String,
}

/// The default microphone and speakers in a call (stopped when dropped).
pub struct DeviceAudio {
    playback: Arc<Mutex<Playback>>,
    counters: Arc<Counters>,
    muted: Arc<AtomicBool>,
    /// The audio thread's orders (dropped: it stops).
    orders: Option<mpsc::Sender<Order>>,
    thread: Option<thread::JoinHandle<()>>,
}

/// What the audio thread is told.
enum Order {
    /// Play on this output (`None`: the system's default).
    Output(Option<String>),
}

/// A sound output the call can play on.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct AudioOutput {
    /// cpal's id for it (stable while it's plugged in).
    pub id: String,
    pub name: String,
}

impl DeviceAudio {
    /// Opens the default microphone and speakers. `on_mic` gets the microphone, cleaned up, in
    /// 10 ms frames at [`RATE`] (silence while muted), on an audio thread: return quickly.
    pub fn start(on_mic: impl FnMut(&[i16]) + Send + 'static) -> Result<Self, String> {
        let playback = Arc::new(Mutex::new(Playback::default()));
        let counters = Arc::new(Counters::default());
        let muted = Arc::new(AtomicBool::new(false));
        // Echo cancelling, gain control, high-pass filter, noise suppression.
        let apm = Arc::new(Mutex::new(AudioProcessingModule::new(
            true, true, true, true,
        )));
        let (orders_tx, orders_rx) = mpsc::channel::<Order>();
        let (ready_tx, ready_rx) = mpsc::channel::<Result<(), String>>();
        let (queue, mute, counted) = (playback.clone(), muted.clone(), counters.clone());
        // cpal's streams stay on the thread that made them (not every backend lets them move).
        let thread = thread::Builder::new()
            .name("estuary-call-audio".into())
            .spawn(move || match open(&queue, &mute, &apm, &counted, on_mic) {
                Ok(mut streams) => {
                    let _ = ready_tx.send(Ok(()));
                    // Until stopped (the sender dropped).
                    while let Ok(order) = orders_rx.recv() {
                        match order {
                            Order::Output(id) => {
                                let host = cpal::default_host();
                                let device =
                                    match id.and_then(|id| id.parse::<cpal::DeviceId>().ok()) {
                                        Some(id) => host.device_by_id(&id),
                                        None => host.default_output_device(),
                                    };
                                if let Some(device) = device {
                                    // The old one closes first (some devices take one stream).
                                    drop(streams.speakers.take());
                                    match open_speakers(&device, &queue, &apm, &counted) {
                                        Ok(speakers) => streams.speakers = Some(speakers),
                                        Err(_) => {
                                            // Back to the default rather than silence.
                                            streams.speakers =
                                                host.default_output_device().and_then(|d| {
                                                    open_speakers(&d, &queue, &apm, &counted).ok()
                                                });
                                        }
                                    }
                                }
                            }
                        }
                    }
                    drop(streams);
                }
                Err(e) => {
                    let _ = ready_tx.send(Err(e));
                }
            })
            .map_err(|e| format!("cannot start the audio thread: {e}"))?;
        match ready_rx.recv() {
            Ok(Ok(())) => Ok(Self {
                playback,
                counters,
                muted,
                orders: Some(orders_tx),
                thread: Some(thread),
            }),
            Ok(Err(e)) => Err(e),
            Err(_) => Err("the audio thread stopped".to_owned()),
        }
    }

    /// Plays `pcm` (mono, at [`RATE`]) after what's waiting.
    pub fn play(&self, pcm: &[i16]) {
        self.counters
            .received
            .fetch_add(pcm.len() as u64, Ordering::Relaxed);
        let mut playback = lock(&self.playback);
        playback.queue.extend(pcm);
        let excess = playback.queue.len().saturating_sub(MAX_QUEUED);
        if excess > 0 {
            playback.queue.drain(..excess);
        }
    }

    /// Sends silence instead of the microphone, or the microphone again.
    pub fn set_muted(&self, muted: bool) {
        self.muted.store(muted, Ordering::Relaxed);
    }

    /// The sound outputs there are (speakers, headphones, …).
    pub fn outputs() -> Vec<AudioOutput> {
        let Ok(devices) = cpal::default_host().output_devices() else {
            return Vec::new();
        };
        devices
            .filter_map(|device| {
                Some(AudioOutput {
                    id: device.id().ok()?.to_string(),
                    name: device.description().ok()?.name().to_owned(),
                })
            })
            .collect()
    }

    /// Plays on `id` (from [`Self::outputs`]) from now on; `None`: the system's default.
    pub fn set_output(&self, id: Option<String>) {
        if let Some(orders) = &self.orders {
            let _ = orders.send(Order::Output(id));
        }
    }

    /// How the sound went so far.
    pub fn stats(&self) -> DeviceAudioStats {
        let c = &self.counters;
        DeviceAudioStats {
            mic_frames: c.mic_frames.load(Ordering::Relaxed),
            mic_peak_in: c.mic_peak_in.load(Ordering::Relaxed),
            mic_peak_out: c.mic_peak_out.load(Ordering::Relaxed),
            received_samples: c.received.load(Ordering::Relaxed),
            played_frames: c.played_frames.load(Ordering::Relaxed),
            silent_frames: c.silent_frames.load(Ordering::Relaxed),
            underruns: c.underruns.load(Ordering::Relaxed),
            errors: c.errors.load(Ordering::Relaxed),
            first_error: lock(&c.first_error).clone(),
            formats: lock(&c.formats).clone(),
        }
    }
}

fn peak(samples: &[i16]) -> u64 {
    samples
        .iter()
        .map(|s| u64::from(s.unsigned_abs()))
        .max()
        .unwrap_or(0)
}

impl Drop for DeviceAudio {
    fn drop(&mut self) {
        drop(self.orders.take());
        if let Some(thread) = self.thread.take() {
            let _ = thread.join();
        }
    }
}

fn lock<T>(mutex: &Mutex<T>) -> MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(PoisonError::into_inner)
}

/// The microphone and speaker streams, playing.
struct Streams {
    _microphone: cpal::Stream,
    speakers: Option<cpal::Stream>,
}

fn open(
    playback: &Arc<Mutex<Playback>>,
    muted: &Arc<AtomicBool>,
    apm: &Arc<Mutex<AudioProcessingModule>>,
    counters: &Arc<Counters>,
    on_mic: impl FnMut(&[i16]) + Send + 'static,
) -> Result<Streams, String> {
    let host = cpal::default_host();
    let input = host.default_input_device().ok_or("there's no microphone")?;
    let output = host
        .default_output_device()
        .ok_or("there are no speakers")?;
    let input_config = input
        .default_input_config()
        .map_err(|e| format!("the microphone can't be used: {e}"))?;
    *lock(&counters.formats) = format!(
        "microphone {} Hz x {}, {:?}",
        input_config.sample_rate(),
        input_config.channels(),
        input_config.sample_format(),
    );
    let (apm_in, mute, c) = (apm.clone(), muted.clone(), counters.clone());
    let config = input_config.config();
    let microphone = match input_config.sample_format() {
        SampleFormat::F32 => microphone::<f32>(&input, config, apm_in, mute, c, on_mic),
        SampleFormat::I16 => microphone::<i16>(&input, config, apm_in, mute, c, on_mic),
        SampleFormat::I32 => microphone::<i32>(&input, config, apm_in, mute, c, on_mic),
        SampleFormat::U16 => microphone::<u16>(&input, config, apm_in, mute, c, on_mic),
        other => Err(format!(
            "the microphone's format ({other:?}) isn't supported"
        )),
    }?;

    let speakers = open_speakers(&output, playback, apm, counters)?;
    microphone
        .play()
        .map_err(|e| format!("the microphone can't start: {e}"))?;
    Ok(Streams {
        _microphone: microphone,
        speakers: Some(speakers),
    })
}

/// A speaker stream on `device`, playing.
fn open_speakers(
    device: &cpal::Device,
    playback: &Arc<Mutex<Playback>>,
    apm: &Arc<Mutex<AudioProcessingModule>>,
    counters: &Arc<Counters>,
) -> Result<cpal::Stream, String> {
    let output_config = device
        .default_output_config()
        .map_err(|e| format!("the speakers can't be used: {e}"))?;
    {
        let mut formats = lock(&counters.formats);
        let microphone = formats
            .split("; speakers")
            .next()
            .unwrap_or_default()
            .to_owned();
        *formats = format!(
            "{microphone}; speakers {} Hz x {}, {:?}",
            output_config.sample_rate(),
            output_config.channels(),
            output_config.sample_format(),
        );
    }
    let (apm, queue, c) = (apm.clone(), playback.clone(), counters.clone());
    let config = output_config.config();
    let speakers = match output_config.sample_format() {
        SampleFormat::F32 => speakers::<f32>(device, config, apm, queue, c),
        SampleFormat::I16 => speakers::<i16>(device, config, apm, queue, c),
        SampleFormat::I32 => speakers::<i32>(device, config, apm, queue, c),
        SampleFormat::U16 => speakers::<u16>(device, config, apm, queue, c),
        other => Err(format!("the speakers' format ({other:?}) isn't supported")),
    }?;
    speakers
        .play()
        .map_err(|e| format!("the speakers can't start: {e}"))?;
    Ok(speakers)
}

/// The microphone: 10 ms at a time, down to [`RATE`] mono, cleaned up, to `on_mic`.
fn microphone<T>(
    device: &cpal::Device,
    config: StreamConfig,
    apm: Arc<Mutex<AudioProcessingModule>>,
    muted: Arc<AtomicBool>,
    counters: Arc<Counters>,
    mut on_mic: impl FnMut(&[i16]) + Send + 'static,
) -> Result<cpal::Stream, String>
where
    T: SizedSample,
    i16: FromSample<T>,
{
    let channels = usize::from(config.channels);
    let rate = config.sample_rate;
    let per_10ms = (rate / 100) as usize;
    let chunk = per_10ms * channels;
    let mut pending: Vec<i16> = Vec::with_capacity(chunk * 8);
    let mut resampler = AudioResampler::default();
    let errors = counters.clone();
    device
        .build_input_stream(
            config,
            move |data: &[T], _: &cpal::InputCallbackInfo| {
                pending.extend(data.iter().map(|sample| i16::from_sample(*sample)));
                let mut used = 0;
                while pending.len() - used >= chunk {
                    let resampled = resampler.remix_and_resample(
                        &pending[used..used + chunk],
                        per_10ms as u32,
                        channels as u32,
                        rate,
                        1,
                        RATE,
                    );
                    let mut frame = [0i16; FRAME];
                    let n = resampled.len().min(FRAME);
                    frame[..n].copy_from_slice(&resampled[..n]);
                    counters
                        .mic_peak_in
                        .fetch_max(peak(&frame), Ordering::Relaxed);
                    let _ = lock(&apm).process_stream(&mut frame, RATE as i32, 1);
                    if muted.load(Ordering::Relaxed) {
                        frame.fill(0);
                    }
                    counters
                        .mic_peak_out
                        .fetch_max(peak(&frame), Ordering::Relaxed);
                    counters.mic_frames.fetch_add(1, Ordering::Relaxed);
                    on_mic(&frame);
                    used += chunk;
                }
                pending.drain(..used);
            },
            move |e| errors.error(&e),
            None,
        )
        .map_err(|e| format!("the microphone can't be opened: {e}"))
}

/// The speakers: the call's sound 10 ms at a time (silence while there's none), told to the
/// echo canceller, then up to the speakers' rate and channels.
fn speakers<T>(
    device: &cpal::Device,
    config: StreamConfig,
    apm: Arc<Mutex<AudioProcessingModule>>,
    playback: Arc<Mutex<Playback>>,
    counters: Arc<Counters>,
) -> Result<cpal::Stream, String>
where
    T: SizedSample + FromSample<i16>,
{
    let channels = usize::from(config.channels);
    let rate = config.sample_rate;
    // Ready for the speakers (their rate and channels), as 16-bit.
    let mut staged: VecDeque<i16> = VecDeque::new();
    let mut resampler = AudioResampler::default();
    let errors = counters.clone();
    device
        .build_output_stream(
            config,
            move |out: &mut [T], _: &cpal::OutputCallbackInfo| {
                let mut written = 0;
                while written < out.len() {
                    if staged.is_empty() {
                        let mut frame = [0i16; FRAME];
                        {
                            let mut waiting = lock(&playback);
                            if !waiting.started && waiting.queue.len() >= PREBUFFER {
                                waiting.started = true;
                            }
                            if waiting.started {
                                if waiting.queue.len() >= FRAME {
                                    for (slot, sample) in
                                        frame.iter_mut().zip(waiting.queue.drain(..FRAME))
                                    {
                                        *slot = sample;
                                    }
                                    counters.played_frames.fetch_add(1, Ordering::Relaxed);
                                } else {
                                    // Ran dry: wait for some again.
                                    waiting.started = false;
                                    counters.underruns.fetch_add(1, Ordering::Relaxed);
                                    counters.silent_frames.fetch_add(1, Ordering::Relaxed);
                                }
                            } else {
                                counters.silent_frames.fetch_add(1, Ordering::Relaxed);
                            }
                        }
                        let _ = lock(&apm).process_reverse_stream(&mut frame, RATE as i32, 1);
                        let resampled = resampler.remix_and_resample(
                            &frame,
                            FRAME as u32,
                            1,
                            RATE,
                            channels as u32,
                            rate,
                        );
                        staged.extend(resampled);
                        if staged.is_empty() {
                            break;
                        }
                    }
                    let n = (out.len() - written).min(staged.len());
                    for (slot, sample) in
                        out[written..written + n].iter_mut().zip(staged.drain(..n))
                    {
                        *slot = T::from_sample(sample);
                    }
                    written += n;
                }
            },
            move |e| errors.error(&e),
            None,
        )
        .map_err(|e| format!("the speakers can't be opened: {e}"))
}

#[cfg(test)]
mod tests {
    use std::sync::atomic::AtomicUsize;

    use super::*;

    /// Opens this computer's microphone and speakers for a moment: frames come, playing works.
    /// Needs audio devices (`cargo test -- --ignored`).
    #[test]
    #[ignore = "needs a microphone and speakers"]
    fn devices_open() {
        let frames = Arc::new(AtomicUsize::new(0));
        let counted = frames.clone();
        let audio = DeviceAudio::start(move |frame| {
            assert_eq!(frame.len(), FRAME);
            counted.fetch_add(1, Ordering::Relaxed);
        })
        .expect("devices open");
        audio.play(&[0; FRAME * 20]);
        thread::sleep(std::time::Duration::from_millis(1500));
        let stats = audio.stats();
        drop(audio);
        eprintln!("{stats:?}");
        assert!(
            frames.load(Ordering::Relaxed) > 10,
            "the microphone sent frames"
        );
        assert!(stats.played_frames > 0, "what was given played");
    }
}
