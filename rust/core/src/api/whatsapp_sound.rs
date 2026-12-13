//! A WhatsApp call's sound played and recorded by the core itself, on the desktop: the
//! computer's microphone goes straight into the call and the other side straight to its speakers
//! (`estuary_desktop_calls::DeviceAudio`, with echo cancelling), without passing through the app.
//! Android's app records and plays the sound itself, so there [`Sound::start`] says it isn't done
//! here and the rest does nothing.

#[cfg(any(target_os = "windows", target_os = "linux"))]
mod desktop {
    use std::sync::{Arc, Mutex, MutexGuard, PoisonError, Weak};

    use estuary_desktop_calls::{DEVICE_AUDIO_RATE, DeviceAudio};

    use crate::{error::CoreError, networks::whatsapp::calls::NativeCall};

    /// The longest Opus packet (120 ms) at the call's rate.
    const MAX_PACKET_SAMPLES: usize = DEVICE_AUDIO_RATE as usize / 1000 * 120;

    struct Playing {
        audio: DeviceAudio,
        /// The other side's packets (calls with one person).
        decoder: opus::Decoder,
        /// Packets decoded and not, and group sound handed in (for the log).
        decoded: u64,
        undecodable: u64,
        mixed: u64,
    }

    /// The call's sound on this computer, once started (shared by the call and its events).
    #[derive(Clone, Default)]
    pub(crate) struct Sound(Arc<Mutex<Option<Playing>>>);

    impl Sound {
        fn playing(&self) -> MutexGuard<'_, Option<Playing>> {
            self.0.lock().unwrap_or_else(PoisonError::into_inner)
        }

        /// Opens the microphone (into `call`) and the speakers.
        pub(crate) fn start(&self, call: Weak<NativeCall>) -> Result<(), CoreError> {
            let mut playing = self.playing();
            if playing.is_some() {
                return Ok(());
            }
            let decoder =
                opus::Decoder::new(DEVICE_AUDIO_RATE, opus::Channels::Mono).map_err(|e| {
                    CoreError::unsupported(format!("cannot decode the call's audio: {e}"))
                })?;
            // A weak reference: the call owns this (through its events), not the other way.
            let audio = DeviceAudio::start(move |frame| {
                if let Some(call) = call.upgrade() {
                    call.send_audio(frame);
                }
            })
            .map_err(CoreError::unsupported)?;
            tracing::info!("WhatsApp call sound: the computer's microphone and speakers are on");
            *playing = Some(Playing {
                audio,
                decoder,
                decoded: 0,
                undecodable: 0,
                mixed: 0,
            });
            Ok(())
        }

        /// Plays one of the other side's Opus packets; `false` when the app plays them.
        pub(crate) fn play_packet(&self, packet: &[u8]) -> bool {
            let mut playing = self.playing();
            let Some(playing) = playing.as_mut() else {
                return false;
            };
            let mut pcm = [0i16; MAX_PACKET_SAMPLES];
            // A packet that doesn't decode is a gap, like a lost one.
            match playing.decoder.decode(packet, &mut pcm, false) {
                Ok(samples) => {
                    playing.decoded += 1;
                    playing.audio.play(&pcm[..samples]);
                }
                Err(e) => {
                    playing.undecodable += 1;
                    if playing.undecodable <= 3 {
                        tracing::warn!(
                            "WhatsApp call sound: a packet of {} bytes didn't decode: {e}",
                            packet.len()
                        );
                    }
                }
            }
            true
        }

        /// Plays a group call's mixed sound; `false` when the app plays it.
        pub(crate) fn play_pcm(&self, pcm: &[i16]) -> bool {
            match self.playing().as_mut() {
                Some(playing) => {
                    playing.mixed += 1;
                    playing.audio.play(pcm);
                    true
                }
                None => false,
            }
        }

        /// Plays on output `id` (from `DeviceAudio::outputs`) from now on.
        pub(crate) fn set_output(&self, id: String) {
            if let Some(playing) = self.playing().as_ref() {
                playing.audio.set_output(Some(id));
            }
        }

        /// Sends silence instead of the microphone, or the microphone again.
        pub(crate) fn set_muted(&self, muted: bool) {
            if let Some(playing) = self.playing().as_ref() {
                playing.audio.set_muted(muted);
            }
        }

        /// Closes the microphone and speakers.
        pub(crate) fn stop(&self) {
            // Dropped outside the lock: closing the devices waits for their thread.
            let stopped = self.playing().take();
            if let Some(playing) = stopped {
                // Counts and levels only.
                tracing::info!(
                    "WhatsApp call sound: {} packets decoded, {} not, {} group chunks; {:?}",
                    playing.decoded,
                    playing.undecodable,
                    playing.mixed,
                    playing.audio.stats(),
                );
                drop(playing);
            }
        }
    }
}

#[cfg(any(target_os = "windows", target_os = "linux"))]
pub(crate) use desktop::Sound;

/// The app plays and records the sound here: nothing to do.
#[cfg(not(any(target_os = "windows", target_os = "linux")))]
#[derive(Clone, Default)]
pub(crate) struct Sound;

#[cfg(not(any(target_os = "windows", target_os = "linux")))]
impl Sound {
    pub(crate) fn start(
        &self,
        _call: std::sync::Weak<crate::networks::whatsapp::calls::NativeCall>,
    ) -> Result<(), crate::error::CoreError> {
        Err(crate::error::CoreError::unsupported(
            "the app plays the call's sound itself here",
        ))
    }

    pub(crate) fn play_packet(&self, _packet: &[u8]) -> bool {
        false
    }

    pub(crate) fn play_pcm(&self, _pcm: &[i16]) -> bool {
        false
    }

    pub(crate) fn set_muted(&self, _muted: bool) {}

    pub(crate) fn set_output(&self, _id: String) {}

    pub(crate) fn stop(&self) {}
}
