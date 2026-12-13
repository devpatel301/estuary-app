//! A WhatsApp call's video made and shown by the core itself, on the desktop: the other side's
//! pictures are decoded here and the app asks for them as it draws, and the computer's camera or a
//! shared screen is encoded here and sent (`estuary_desktop_calls::EncodedVideo`, with the H.264
//! codecs of LiveKit's WebRTC). Android's app does its own video, so there [`Video::start`] says
//! it isn't done here and the rest does nothing.

/// The key of the other person's pictures in a call with one person (a group call's are its
/// participants' keys; ours is "").
pub(crate) const PEER: &str = "peer";

#[cfg(any(target_os = "windows", target_os = "linux"))]
mod desktop {
    use std::sync::{Arc, Mutex, MutexGuard, PoisonError, Weak};

    use estuary_desktop_calls::{EncodedVideo, ShareSource};

    use crate::{
        api::call_media::{CallVideoFrame, ScreenShareSource},
        error::CoreError,
        networks::whatsapp::calls::{NativeCall, Picture},
    };

    /// The call's video on this computer, once started (shared by the call and its events).
    #[derive(Clone, Default)]
    pub(crate) struct Video(Arc<Mutex<Option<Arc<EncodedVideo>>>>);

    /// Microseconds of capture time on the 90 kHz RTP clock, wrapping.
    #[allow(clippy::cast_possible_truncation)]
    fn rtp_time(at: std::time::Duration) -> u32 {
        ((at.as_micros() as u64).wrapping_mul(9) / 100) as u32
    }

    impl Video {
        fn slot(&self) -> MutexGuard<'_, Option<Arc<EncodedVideo>>> {
            self.0.lock().unwrap_or_else(PoisonError::into_inner)
        }

        fn current(&self) -> Option<Arc<EncodedVideo>> {
            self.slot().clone()
        }

        /// Starts decoding the others' pictures here.
        pub(crate) fn start(&self, call: Weak<NativeCall>) -> Result<(), CoreError> {
            let mut slot = self.slot();
            if slot.is_some() {
                return Ok(());
            }
            let video = EncodedVideo::new(move || {
                if let Some(call) = call.upgrade() {
                    call.request_keyframe();
                }
            })
            .map_err(CoreError::unsupported)?;
            *slot = Some(Arc::new(video));
            Ok(())
        }

        /// One picture from `key`; handed back when the app shows them.
        pub(crate) fn receive(&self, key: &str, picture: Picture) -> Option<Picture> {
            match self.current() {
                Some(video) => {
                    video.receive(key, picture.data, picture.rotation);
                    None
                }
                None => Some(picture),
            }
        }

        /// `key` left the call: their picture goes.
        pub(crate) fn forget(&self, key: &str) {
            if let Some(video) = self.current() {
                video.forget(key);
            }
        }

        /// The other side asked for a keyframe; `false` when the app's encoder makes them.
        pub(crate) fn keyframe_needed(&self) -> bool {
            match self.current() {
                Some(video) => {
                    video.keyframe_needed();
                    true
                }
                None => false,
            }
        }

        fn sender(call: &Arc<NativeCall>) -> estuary_desktop_calls::SendPicture {
            let call = Arc::downgrade(call);
            Box::new(move |data, at| {
                call.upgrade()
                    .is_some_and(|call| call.send_video(data.to_vec(), rtp_time(at)))
            })
        }

        /// Sends the camera, or stops sending it (blocks while the camera opens).
        pub(crate) fn camera(&self, call: &Arc<NativeCall>, on: bool) -> Result<(), CoreError> {
            let video = self
                .current()
                .ok_or_else(|| CoreError::unsupported("the call's video isn't started"))?;
            if !on {
                call.set_camera(false);
                video.stop_sending();
                return Ok(());
            }
            // Video on first: pictures sent before it are dropped without a word.
            call.set_camera(true);
            if let Err(e) = video.send_camera(Self::sender(call)) {
                call.set_camera(false);
                return Err(CoreError::unsupported(e));
            }
            Ok(())
        }

        /// Switches to the next camera while it's sent (blocks while it opens).
        pub(crate) fn flip_camera(&self, call: &Arc<NativeCall>) -> Result<(), CoreError> {
            let video = self
                .current()
                .ok_or_else(|| CoreError::unsupported("the call's video isn't started"))?;
            video
                .flip_camera(Self::sender(call))
                .map(|_| ())
                .map_err(CoreError::unsupported)
        }

        /// Shares `source` in place of the camera (a group is told it's a screen), or stops
        /// (blocks while the capture starts).
        pub(crate) fn screen(
            &self,
            call: &Arc<NativeCall>,
            source: Option<ScreenShareSource>,
        ) -> Result<(), CoreError> {
            let video = self
                .current()
                .ok_or_else(|| CoreError::unsupported("the call's video isn't started"))?;
            let group = call.is_group();
            let Some(source) = source else {
                if group {
                    call.set_screen_share(false);
                } else {
                    call.set_camera(false);
                }
                video.stop_sending();
                return Ok(());
            };
            if group {
                call.set_screen_share(true);
            } else {
                call.set_camera(true);
            }
            let source = ShareSource {
                id: source.id,
                title: source.title,
                window: source.window,
            };
            if let Err(e) = video.send_screen(&source, Self::sender(call)) {
                if group {
                    call.set_screen_share(false);
                } else {
                    call.set_camera(false);
                }
                return Err(CoreError::unsupported(e));
            }
            Ok(())
        }

        pub(crate) fn frame(
            &self,
            key: &str,
            after: u64,
            max_width: u32,
            max_height: u32,
        ) -> Option<CallVideoFrame> {
            self.current()?
                .picture(key, after, max_width, max_height)
                .map(|p| CallVideoFrame {
                    serial: p.serial,
                    width: p.width,
                    height: p.height,
                    rgba: p.rgba,
                })
        }

        #[allow(clippy::cast_possible_truncation)]
        pub(crate) fn age_ms(&self, key: &str) -> Option<u64> {
            self.current()?.age(key).map(|age| age.as_millis() as u64)
        }

        /// Stops the camera or screen and the decoding.
        pub(crate) fn stop(&self) {
            // Dropped outside the lock: stopping waits for the threads.
            let stopped = self.slot().take();
            drop(stopped);
        }
    }
}

#[cfg(any(target_os = "windows", target_os = "linux"))]
pub(crate) use desktop::Video;

/// The app does the video here: nothing to do.
#[cfg(not(any(target_os = "windows", target_os = "linux")))]
#[derive(Clone, Default)]
pub(crate) struct Video;

#[cfg(not(any(target_os = "windows", target_os = "linux")))]
#[allow(clippy::unused_self)]
impl Video {
    pub(crate) fn start(
        &self,
        _call: std::sync::Weak<crate::networks::whatsapp::calls::NativeCall>,
    ) -> Result<(), crate::error::CoreError> {
        Err(crate::error::CoreError::unsupported(
            "the app does the call's video itself here",
        ))
    }

    pub(crate) fn receive(
        &self,
        _key: &str,
        picture: crate::networks::whatsapp::calls::Picture,
    ) -> Option<crate::networks::whatsapp::calls::Picture> {
        Some(picture)
    }

    pub(crate) fn forget(&self, _key: &str) {}

    pub(crate) fn flip_camera(
        &self,
        _call: &std::sync::Arc<crate::networks::whatsapp::calls::NativeCall>,
    ) -> Result<(), crate::error::CoreError> {
        Err(crate::error::CoreError::unsupported(
            "the app does the call's video itself here",
        ))
    }

    pub(crate) fn keyframe_needed(&self) -> bool {
        false
    }

    pub(crate) fn camera(
        &self,
        _call: &std::sync::Arc<crate::networks::whatsapp::calls::NativeCall>,
        _on: bool,
    ) -> Result<(), crate::error::CoreError> {
        Err(crate::error::CoreError::unsupported(
            "the app does the call's video itself here",
        ))
    }

    pub(crate) fn screen(
        &self,
        _call: &std::sync::Arc<crate::networks::whatsapp::calls::NativeCall>,
        _source: Option<super::call_media::ScreenShareSource>,
    ) -> Result<(), crate::error::CoreError> {
        Err(crate::error::CoreError::unsupported(
            "the app does the call's video itself here",
        ))
    }

    pub(crate) fn frame(
        &self,
        _key: &str,
        _after: u64,
        _max_width: u32,
        _max_height: u32,
    ) -> Option<super::call_media::CallVideoFrame> {
        None
    }

    pub(crate) fn age_ms(&self, _key: &str) -> Option<u64> {
        None
    }

    pub(crate) fn stop(&self) {}
}
