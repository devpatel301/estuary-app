//! Audio for apps without a system player for every format (the desktop app): voice notes and
//! audio messages decoded to 16-bit PCM for playing, a chunk at a time, and recorded voice notes
//! written as Ogg/Opus (48 kHz, mono, 32 kbit/s, as the Android app records them).
//!
//! Containers and most codecs are symphonia's; Opus, which symphonia can't decode, is libopus
//! (the `opus` crate WhatsApp calls already build).

use std::{
    fs::File,
    io::{BufWriter, Write},
    sync::{Arc, Mutex},
};

use ogg::writing::{PacketWriteEndInfo, PacketWriter};
use symphonia::core::{
    codecs::audio::{AudioDecoder as SymphoniaDecoder, AudioDecoderOptions, well_known::CODEC_ID_OPUS},
    codecs::CodecParameters,
    errors::Error as SymphoniaError,
    formats::{FormatOptions, FormatReader, SeekMode, SeekTo, TrackType, probe::Hint},
    io::{MediaSourceStream, MediaSourceStreamOptions},
    meta::MetadataOptions,
    packet::Packet,
    units::{Time, TimeBase, Timestamp},
};

use crate::error::CoreError;

/// Opus always decodes and encodes at 48 kHz here.
const OPUS_RATE: u32 = 48_000;
/// The longest Opus packet: 120 ms.
const OPUS_MAX_FRAMES: usize = 5_760;
/// Recorded voice notes: 20 ms frames at 32 kbit/s.
const VOICE_FRAME: usize = 960;
const VOICE_BITRATE: i32 = 32_000;

fn audio_error(what: &str, e: impl std::fmt::Display) -> CoreError {
    CoreError::invalid_argument(format!("{what}: {e}"))
}

/// An audio file decoded to interleaved 16-bit little-endian PCM, read with [`Self::next_chunk`].
#[derive(uniffi::Object)]
pub struct AudioDecoder {
    sample_rate: u32,
    channels: u32,
    duration_ms: Option<u64>,
    state: Mutex<Decoding>,
}

enum Codec {
    Symphonia(Box<dyn SymphoniaDecoder>),
    Opus { decoder: opus::Decoder, channels: usize },
}

struct Decoding {
    format: Box<dyn FormatReader>,
    track_id: u32,
    time_base: Option<TimeBase>,
    codec: Codec,
    /// Frames to drop before the next ones count (after a seek, to land where asked).
    skip_frames: u64,
    /// Decoded before it was asked for (opening needed it to learn the format).
    pending: Vec<i16>,
    position_ms: u64,
}

#[uniffi::export]
impl AudioDecoder {
    /// Opens the audio file at [path] (Ogg/Opus voice notes, MP3, M4A/AAC, FLAC, WAV, …).
    #[uniffi::constructor]
    pub fn open(path: String) -> Result<Arc<Self>, CoreError> {
        let file = File::open(&path).map_err(|e| CoreError::storage(format!("can't open the audio file: {e}")))?;
        let stream = MediaSourceStream::new(Box::new(file), MediaSourceStreamOptions::default());
        let mut hint = Hint::new();
        if let Some(extension) = std::path::Path::new(&path).extension().and_then(|e| e.to_str()) {
            hint.with_extension(extension);
        }
        let format = symphonia::default::get_probe()
            .probe(&hint, stream, FormatOptions::default(), MetadataOptions::default())
            .map_err(|e| audio_error("not an audio file Estuary can play", e))?;
        let track = format
            .first_track_known_codec(TrackType::Audio)
            .ok_or_else(|| CoreError::unsupported("the file has no audio Estuary can play"))?;
        let Some(CodecParameters::Audio(params)) = track.codec_params.clone() else {
            return Err(CoreError::unsupported("the file has no audio Estuary can play"));
        };
        let track_id = track.id;
        let time_base = track.time_base;
        let duration_ms = match (time_base, track.num_frames) {
            (Some(base), Some(frames)) => base
                .calc_time(Timestamp::new(frames as i64))
                .map(|t| t.as_millis().max(0) as u64),
            _ => None,
        };
        let (codec, mut sample_rate, mut channels) = if params.codec == CODEC_ID_OPUS {
            // OpusHead: channel count at byte 9 (mapping family 0 only: mono and stereo).
            let channels = params
                .extra_data
                .as_deref()
                .filter(|head| head.starts_with(b"OpusHead") && head.len() >= 19)
                .map(|head| head[9] as usize)
                .or_else(|| params.channels.as_ref().map(|c| c.count()))
                .unwrap_or(1);
            let layout = match channels {
                1 => opus::Channels::Mono,
                2 => opus::Channels::Stereo,
                _ => return Err(CoreError::unsupported("Opus audio with more than two channels")),
            };
            let decoder = opus::Decoder::new(OPUS_RATE, layout).map_err(|e| audio_error("Opus", e))?;
            (Codec::Opus { decoder, channels }, Some(OPUS_RATE), Some(channels as u32))
        } else {
            let decoder = symphonia::default::get_codecs()
                .make_audio_decoder(&params, &AudioDecoderOptions::default())
                .map_err(|e| audio_error("an audio codec Estuary can't play", e))?;
            let rate = params.sample_rate;
            let channels = params.channels.as_ref().map(|c| c.count() as u32);
            (Codec::Symphonia(decoder), rate, channels)
        };
        let mut state = Decoding { format, track_id, time_base, codec, skip_frames: 0, pending: Vec::new(), position_ms: 0 };
        // Some files say their rate or channels only in their first packet.
        if (sample_rate.is_none() || channels.is_none())
            && let Some((rate, count)) = state.decode_next()?
        {
            sample_rate = sample_rate.or(Some(rate));
            channels = channels.or(Some(count));
        }
        Ok(Arc::new(Self {
            sample_rate: sample_rate.unwrap_or(OPUS_RATE),
            channels: channels.unwrap_or(1).max(1),
            duration_ms,
            state: Mutex::new(state),
        }))
    }

    pub fn sample_rate(&self) -> u32 {
        self.sample_rate
    }

    pub fn channels(&self) -> u32 {
        self.channels
    }

    /// How long it plays, when the file says.
    pub fn duration_ms(&self) -> Option<u64> {
        self.duration_ms
    }

    /// Where the next chunk starts.
    pub fn position_ms(&self) -> u64 {
        self.state.lock().map(|s| s.position_ms).unwrap_or(0)
    }

    /// The next samples: interleaved, 16-bit little-endian. Empty at the end.
    pub fn next_chunk(&self) -> Result<Vec<u8>, CoreError> {
        let mut state = self.state.lock().map_err(|_| CoreError::invalid_argument("the decoder failed before"))?;
        loop {
            if !state.pending.is_empty() {
                let samples = std::mem::take(&mut state.pending);
                return Ok(samples.iter().flat_map(|s| s.to_le_bytes()).collect());
            }
            if state.decode_next()?.is_none() {
                return Ok(Vec::new());
            }
        }
    }

    /// Goes to [position_ms] (the start of the next chunk); returns where it got to.
    pub fn seek(&self, position_ms: u64) -> Result<u64, CoreError> {
        let mut state = self.state.lock().map_err(|_| CoreError::invalid_argument("the decoder failed before"))?;
        let track_id = state.track_id;
        let seeked = state
            .format
            .seek(SeekMode::Accurate, SeekTo::Time { time: Time::from_millis_u64(position_ms), track_id: Some(track_id) })
            .map_err(|e| audio_error("can't seek in the audio", e))?;
        match &mut state.codec {
            Codec::Symphonia(decoder) => decoder.reset(),
            Codec::Opus { decoder, .. } => {
                let _ = decoder.reset_state();
            }
        }
        state.pending.clear();
        state.skip_frames = (seeked.required_ts.get() - seeked.actual_ts.get()).max(0) as u64;
        state.position_ms = position_ms;
        Ok(position_ms)
    }
}

impl Decoding {
    /// Decodes the next packet of the track into [Self::pending]: its rate and channel count, or
    /// `None` at the end.
    fn decode_next(&mut self) -> Result<Option<(u32, u32)>, CoreError> {
        loop {
            let packet = match self.format.next_packet() {
                Ok(Some(packet)) => packet,
                Ok(None) => return Ok(None),
                Err(SymphoniaError::IoError(e)) if e.kind() == std::io::ErrorKind::UnexpectedEof => return Ok(None),
                Err(SymphoniaError::ResetRequired) => return Ok(None),
                Err(e) => return Err(audio_error("can't read the audio", e)),
            };
            if packet.track_id != self.track_id {
                continue;
            }
            if let Some(base) = self.time_base
                && let Some(time) = base.calc_time(packet.pts)
            {
                self.position_ms = time.as_millis().max(0) as u64;
            }
            let (samples, rate, channels) = match self.decode(&packet) {
                Ok(Some(decoded)) => decoded,
                Ok(None) => continue,
                Err(e) => return Err(e),
            };
            let skip = (self.skip_frames as usize * channels as usize).min(samples.len());
            self.skip_frames -= (skip / channels.max(1) as usize) as u64;
            self.pending.extend_from_slice(&samples[skip..]);
            if !self.pending.is_empty() {
                return Ok(Some((rate, channels)));
            }
        }
    }

    /// One packet's samples, with its rate and channel count; `None` for a packet to skip.
    fn decode(&mut self, packet: &Packet) -> Result<Option<(Vec<i16>, u32, u32)>, CoreError> {
        match &mut self.codec {
            Codec::Symphonia(decoder) => match decoder.decode(packet) {
                Ok(buffer) => {
                    let spec = buffer.spec();
                    let (rate, channels) = (spec.rate(), spec.channels().count() as u32);
                    let mut samples = Vec::with_capacity(buffer.samples_interleaved());
                    buffer.copy_to_vec_interleaved::<i16>(&mut samples);
                    Ok(Some((samples, rate, channels)))
                }
                // A damaged packet: the rest may still play.
                Err(SymphoniaError::DecodeError(_)) => Ok(None),
                Err(SymphoniaError::ResetRequired) => {
                    decoder.reset();
                    Ok(None)
                }
                Err(e) => Err(audio_error("can't decode the audio", e)),
            },
            Codec::Opus { decoder, channels } => {
                let channels = *channels;
                let mut out = vec![0i16; OPUS_MAX_FRAMES * channels];
                let frames = match decoder.decode(&packet.data, &mut out, false) {
                    Ok(frames) => frames,
                    Err(_) => return Ok(None),
                };
                // The encoder's delay at the start (pre-skip) and the padding at the end.
                let start = (packet.trim_start.get() as usize).min(frames);
                let end = frames.saturating_sub(packet.trim_end.get() as usize).max(start);
                out.truncate(end * channels);
                out.drain(..start * channels);
                Ok(Some((out, OPUS_RATE, channels as u32)))
            }
        }
    }
}

/// A voice note being recorded: 48 kHz mono 16-bit PCM in ([`Self::write`]), an Ogg/Opus file out.
#[derive(uniffi::Object)]
pub struct VoiceNoteWriter {
    state: Mutex<Option<Recording>>,
}

struct Recording {
    encoder: opus::Encoder,
    writer: PacketWriter<'static, BufWriter<File>>,
    serial: u32,
    /// The encoder's delay, in samples: players skip it.
    pre_skip: u64,
    /// Samples waiting for a whole frame.
    waiting: Vec<i16>,
    /// Samples given so far.
    samples: u64,
    /// Frames encoded so far.
    frames: u64,
    /// The last packet, written once the next one (or the end) says how its page ends.
    last: Option<Vec<u8>>,
}

#[uniffi::export]
impl VoiceNoteWriter {
    /// Starts the voice note file at [path].
    #[uniffi::constructor]
    pub fn create(path: String) -> Result<Arc<Self>, CoreError> {
        let file = File::create(&path).map_err(|e| CoreError::storage(format!("can't create the voice note: {e}")))?;
        let mut encoder = opus::Encoder::new(OPUS_RATE, opus::Channels::Mono, opus::Application::Voip)
            .map_err(|e| audio_error("Opus", e))?;
        encoder.set_bitrate(opus::Bitrate::Bits(VOICE_BITRATE)).map_err(|e| audio_error("Opus", e))?;
        let pre_skip = encoder.get_lookahead().map_err(|e| audio_error("Opus", e))?.max(0) as u64;
        let serial = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map(|d| d.subsec_nanos() ^ d.as_secs() as u32)
            .unwrap_or(1);
        let mut writer = PacketWriter::new(BufWriter::new(file));
        let io = |e: std::io::Error| CoreError::storage(format!("can't write the voice note: {e}"));
        writer.write_packet(opus_head(pre_skip as u16), serial, PacketWriteEndInfo::EndPage, 0).map_err(io)?;
        writer.write_packet(opus_tags(), serial, PacketWriteEndInfo::EndPage, 0).map_err(io)?;
        Ok(Arc::new(Self {
            state: Mutex::new(Some(Recording {
                encoder,
                writer,
                serial,
                pre_skip,
                waiting: Vec::with_capacity(VOICE_FRAME),
                samples: 0,
                frames: 0,
                last: None,
            })),
        }))
    }

    /// Adds [pcm]: 16-bit little-endian mono samples at 48 kHz.
    pub fn write(&self, pcm: Vec<u8>) -> Result<(), CoreError> {
        let mut guard = self.state.lock().map_err(|_| CoreError::invalid_argument("the recording failed before"))?;
        let recording = guard.as_mut().ok_or_else(|| CoreError::invalid_argument("the voice note is finished"))?;
        for pair in pcm.as_chunks::<2>().0 {
            recording.waiting.push(i16::from_le_bytes(*pair));
            recording.samples += 1;
            if recording.waiting.len() == VOICE_FRAME {
                recording.encode_waiting()?;
            }
        }
        Ok(())
    }

    /// Ends the file; returns how long the voice note plays, in ms.
    pub fn finish(&self) -> Result<u64, CoreError> {
        let mut guard = self.state.lock().map_err(|_| CoreError::invalid_argument("the recording failed before"))?;
        let mut recording = guard.take().ok_or_else(|| CoreError::invalid_argument("the voice note is finished"))?;
        if !recording.waiting.is_empty() || recording.frames == 0 {
            recording.waiting.resize(VOICE_FRAME, 0);
            recording.encode_waiting()?;
        }
        let io = |e: std::io::Error| CoreError::storage(format!("can't write the voice note: {e}"));
        // The last page's position is where the sound ends: players drop the padding after it.
        let end = recording.pre_skip + recording.samples;
        if let Some(last) = recording.last.take() {
            recording.writer.write_packet(last, recording.serial, PacketWriteEndInfo::EndStream, end).map_err(io)?;
        }
        recording.writer.inner_mut().flush().map_err(io)?;
        Ok(recording.samples * 1000 / OPUS_RATE as u64)
    }
}

impl Recording {
    /// Encodes the waiting frame, writing the packet before it.
    fn encode_waiting(&mut self) -> Result<(), CoreError> {
        let mut packet = vec![0u8; 1500];
        let size = self.encoder.encode(&self.waiting, &mut packet).map_err(|e| audio_error("Opus", e))?;
        packet.truncate(size);
        self.waiting.clear();
        if let Some(previous) = self.last.replace(packet) {
            // The previous packet ends where this frame starts.
            let position = self.pre_skip + self.frames * VOICE_FRAME as u64;
            self.writer
                .write_packet(previous, self.serial, PacketWriteEndInfo::NormalPacket, position)
                .map_err(|e| CoreError::storage(format!("can't write the voice note: {e}")))?;
        }
        self.frames += 1;
        Ok(())
    }
}

/// The Opus identification header (RFC 7845): one channel, 48 kHz, no gain, mapping family 0.
fn opus_head(pre_skip: u16) -> Vec<u8> {
    let mut head = b"OpusHead".to_vec();
    head.push(1);
    head.push(1);
    head.extend_from_slice(&pre_skip.to_le_bytes());
    head.extend_from_slice(&OPUS_RATE.to_le_bytes());
    head.extend_from_slice(&0i16.to_le_bytes());
    head.push(0);
    head
}

/// The Opus comment header: the vendor, no comments.
fn opus_tags() -> Vec<u8> {
    let vendor = b"Estuary";
    let mut tags = b"OpusTags".to_vec();
    tags.extend_from_slice(&(vendor.len() as u32).to_le_bytes());
    tags.extend_from_slice(vendor);
    tags.extend_from_slice(&0u32.to_le_bytes());
    tags
}

#[cfg(test)]
mod tests {
    use super::*;

    /// One second of a 440 Hz tone, recorded and played back: same length, still a tone.
    #[test]
    fn voice_note_round_trip() {
        let dir = std::env::temp_dir().join(format!("estuary-audio-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let path = dir.join("note.ogg").to_string_lossy().into_owned();

        let writer = VoiceNoteWriter::create(path.clone()).unwrap();
        let tone: Vec<u8> = (0..OPUS_RATE as usize)
            .map(|i| ((i as f32 * 440.0 * std::f32::consts::TAU / OPUS_RATE as f32).sin() * 8_000.0) as i16)
            .flat_map(|s| s.to_le_bytes())
            .collect();
        // In uneven pieces, as a microphone gives them.
        for piece in tone.chunks(1234) {
            writer.write(piece.to_vec()).unwrap();
        }
        assert_eq!(writer.finish().unwrap(), 1000);

        let decoder = AudioDecoder::open(path).unwrap();
        assert_eq!((decoder.sample_rate(), decoder.channels()), (OPUS_RATE, 1));
        let mut pcm = Vec::new();
        loop {
            let chunk = decoder.next_chunk().unwrap();
            if chunk.is_empty() {
                break;
            }
            pcm.extend(chunk.as_chunks::<2>().0.iter().map(|b| i16::from_le_bytes(*b)));
        }
        assert_eq!(pcm.len(), OPUS_RATE as usize, "the encoder's delay and the padding are trimmed");
        let loud = pcm[OPUS_RATE as usize / 4..OPUS_RATE as usize * 3 / 4].iter().map(|s| s.unsigned_abs() as u64).max().unwrap();
        assert!(loud > 4_000, "the tone survived ({loud})");

        // Seeking to the middle and reading on gives the second half.
        decoder.seek(500).unwrap();
        let mut rest = 0;
        loop {
            let chunk = decoder.next_chunk().unwrap();
            if chunk.is_empty() {
                break;
            }
            rest += chunk.len() / 2;
        }
        assert!((rest as i64 - OPUS_RATE as i64 / 2).abs() < 1_000, "half a second left ({rest})");
        let _ = std::fs::remove_dir_all(dir);
    }
}
