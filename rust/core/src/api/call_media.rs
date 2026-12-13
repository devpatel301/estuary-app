//! A Matrix call's media played by the core: on the desktop, where there's no LiveKit SDK for
//! the app (`estuary-desktop-calls`). Android plays it with the LiveKit Android SDK, so there
//! [`MatrixCall::connect_media`] says it isn't done here. The API is the same everywhere: the
//! bindings are made once for all platforms.

use std::sync::Arc;

use super::calls::MatrixCall;
use crate::{error::CoreError, runtime};

/// How the call's media connection is.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum CallMediaState {
    Connected,
    Reconnecting,
    /// Gone for good: the call is over for this device.
    Disconnected,
}

/// Another device in the call, as heard.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct CallMediaRemote {
    /// `@user:server:DEVICE`, like [`super::types::CallParticipant::participant_id`].
    pub participant_id: String,
    pub speaking: bool,
    /// Its microphone is off.
    pub muted: bool,
    /// Its camera or shared screen is on and coming ([`CallMedia::video_frame`]).
    pub video: bool,
    /// What shows is its shared screen.
    pub screen: bool,
}

/// A screen or window that can be shared in a call.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ScreenShareSource {
    pub id: u64,
    /// The window's title; empty for a screen.
    pub title: String,
    pub window: bool,
}

/// The screens, then the windows, a call can share (desktop; none on Android, whose app asks the
/// system).
#[uniffi::export]
pub fn screen_share_sources() -> Vec<ScreenShareSource> {
    #[cfg(any(target_os = "windows", target_os = "linux"))]
    {
        estuary_desktop_calls::ScreenCapture::sources()
            .into_iter()
            .map(|s| ScreenShareSource {
                id: s.id,
                title: s.title,
                window: s.window,
            })
            .collect()
    }
    #[cfg(not(any(target_os = "windows", target_os = "linux")))]
    {
        Vec::new()
    }
}

/// A sound output a call can play on (desktop).
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct CallAudioOutput {
    pub id: String,
    pub name: String,
}

/// How many cameras this computer has (desktop; 0 on Android, whose app looks itself).
#[uniffi::export]
pub fn camera_count() -> u32 {
    #[cfg(any(target_os = "windows", target_os = "linux"))]
    {
        u32::try_from(estuary_desktop_calls::CameraCapture::count()).unwrap_or(u32::MAX)
    }
    #[cfg(not(any(target_os = "windows", target_os = "linux")))]
    {
        0
    }
}

/// One picture of a call's video, to draw: RGBA, 8 bits each, upright.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct CallVideoFrame {
    /// Grows with every picture: ask for those after it.
    pub serial: u64,
    pub width: u32,
    pub height: u32,
    pub rgba: Vec<u8>,
}

/// Hears a call's media (on core threads: return quickly).
#[uniffi::export(foreign)]
pub trait CallMediaListener: Send + Sync {
    fn on_state(&self, state: CallMediaState);
    /// The other devices, whenever any of them changes.
    fn on_remote(&self, remote: Vec<CallMediaRemote>);
}

/// A call's media, connected by the core ([`MatrixCall::connect_media`]).
#[derive(uniffi::Object)]
pub struct CallMedia {
    #[cfg(any(target_os = "windows", target_os = "linux"))]
    inner: Arc<estuary_desktop_calls::MatrixMedia>,
}

#[uniffi::export]
impl MatrixCall {
    /// Connects the call's media in the core: the microphone sent, the others played on the
    /// computer's audio devices. Desktop only; Android's app does it with the LiveKit SDK.
    pub async fn connect_media(
        &self,
        listener: Arc<dyn CallMediaListener>,
    ) -> Result<Arc<CallMedia>, CoreError> {
        let connection = self.connection();
        runtime::run(async move { connect(connection, listener).await }).await
    }
}

#[cfg(any(target_os = "windows", target_os = "linux"))]
async fn connect(
    connection: super::types::CallConnection,
    listener: Arc<dyn CallMediaListener>,
) -> Result<Arc<CallMedia>, CoreError> {
    use estuary_desktop_calls::{IceServer, MatrixMediaConfig, MediaEvent};
    let config = MatrixMediaConfig {
        server_url: connection.server_url,
        token: connection.token,
        participant_id: connection.participant_id,
        own_key: connection.own_key,
        ice_servers: connection
            .ice_servers
            .into_iter()
            .map(|server| IceServer {
                urls: server.urls,
                username: server.username,
                credential: server.credential,
            })
            .collect(),
    };
    let inner = estuary_desktop_calls::MatrixMedia::connect(config, move |event| match event {
        MediaEvent::Connected => listener.on_state(CallMediaState::Connected),
        MediaEvent::Reconnecting => listener.on_state(CallMediaState::Reconnecting),
        MediaEvent::Disconnected => listener.on_state(CallMediaState::Disconnected),
        MediaEvent::Remote(remote) => listener.on_remote(
            remote
                .into_iter()
                .map(|r| CallMediaRemote {
                    participant_id: r.identity,
                    speaking: r.speaking,
                    muted: r.muted,
                    video: r.video,
                    screen: r.screen,
                })
                .collect(),
        ),
    })
    .await
    .map_err(CoreError::network)?;
    Ok(Arc::new(CallMedia {
        inner: Arc::new(inner),
    }))
}

#[cfg(not(any(target_os = "windows", target_os = "linux")))]
async fn connect(
    _connection: super::types::CallConnection,
    _listener: Arc<dyn CallMediaListener>,
) -> Result<Arc<CallMedia>, CoreError> {
    Err(CoreError::unsupported(
        "the app plays call media itself here",
    ))
}

#[uniffi::export]
impl CallMedia {
    /// Another device's media key (from `MatrixCallListener::on_key`).
    pub fn set_key(&self, participant_id: String, index: u32, key: Vec<u8>) {
        #[cfg(any(target_os = "windows", target_os = "linux"))]
        {
            // Called from the app's threads: LiveKit expects to be inside the core's runtime.
            let _runtime = runtime::handle().enter();
            self.inner.set_key(&participant_id, index, key);
        }
        #[cfg(not(any(target_os = "windows", target_os = "linux")))]
        let _ = (participant_id, index, key);
    }

    /// Turns this device's microphone on or off.
    pub fn set_microphone(&self, on: bool) {
        #[cfg(any(target_os = "windows", target_os = "linux"))]
        {
            // Muting tells the media server, from a task on the runtime.
            let _runtime = runtime::handle().enter();
            self.inner.set_microphone(on);
        }
        #[cfg(not(any(target_os = "windows", target_os = "linux")))]
        let _ = on;
    }

    /// Turns this device's camera on (sent as its camera, seen with `video_frame("")`) or off.
    pub async fn set_camera(self: Arc<Self>, on: bool) -> Result<(), CoreError> {
        #[cfg(any(target_os = "windows", target_os = "linux"))]
        {
            let media = self.inner.clone();
            runtime::run(async move { media.set_camera(on).await.map_err(CoreError::unsupported) })
                .await
        }
        #[cfg(not(any(target_os = "windows", target_os = "linux")))]
        {
            let _ = on;
            Err(CoreError::unsupported(
                "the app plays call media itself here",
            ))
        }
    }

    /// Switches to the next camera while ours is on (with several).
    pub async fn flip_camera(self: Arc<Self>) -> Result<(), CoreError> {
        #[cfg(any(target_os = "windows", target_os = "linux"))]
        {
            let media = self.inner.clone();
            runtime::run(async move { media.flip_camera().await.map_err(CoreError::unsupported) })
                .await
        }
        #[cfg(not(any(target_os = "windows", target_os = "linux")))]
        {
            Err(CoreError::unsupported(
                "the app plays call media itself here",
            ))
        }
    }

    /// The sound outputs the call can play on.
    pub fn audio_outputs(&self) -> Vec<CallAudioOutput> {
        #[cfg(any(target_os = "windows", target_os = "linux"))]
        {
            self.inner
                .audio_outputs()
                .into_iter()
                .map(|o| CallAudioOutput {
                    id: o.id,
                    name: o.name,
                })
                .collect()
        }
        #[cfg(not(any(target_os = "windows", target_os = "linux")))]
        {
            Vec::new()
        }
    }

    /// Plays the call on output `id` (from [`Self::audio_outputs`]).
    pub fn set_audio_output(&self, id: String) -> Result<(), CoreError> {
        #[cfg(any(target_os = "windows", target_os = "linux"))]
        {
            let _runtime = runtime::handle().enter();
            self.inner
                .set_audio_output(&id)
                .map_err(CoreError::unsupported)
        }
        #[cfg(not(any(target_os = "windows", target_os = "linux")))]
        {
            let _ = id;
            Err(CoreError::unsupported(
                "the app plays call media itself here",
            ))
        }
    }

    /// Shares `source` (sent as a shared screen, not shown back here), or stops sharing.
    pub async fn set_screen_share(
        self: Arc<Self>,
        source: Option<ScreenShareSource>,
    ) -> Result<(), CoreError> {
        #[cfg(any(target_os = "windows", target_os = "linux"))]
        {
            let media = self.inner.clone();
            let source = source.map(|s| estuary_desktop_calls::ShareSource {
                id: s.id,
                title: s.title,
                window: s.window,
            });
            runtime::run(async move {
                media
                    .set_screen_share(source)
                    .await
                    .map_err(CoreError::unsupported)
            })
            .await
        }
        #[cfg(not(any(target_os = "windows", target_os = "linux")))]
        {
            let _ = source;
            Err(CoreError::unsupported(
                "the app plays call media itself here",
            ))
        }
    }

    /// `participant_id`'s latest picture (their shared screen, else their camera; `""`: this
    /// device's camera) if there's one after `after`, scaled down to fit `max_width` ×
    /// `max_height`. For the call screen to ask each time it draws.
    pub fn video_frame(
        &self,
        participant_id: String,
        after: u64,
        max_width: u32,
        max_height: u32,
    ) -> Option<CallVideoFrame> {
        #[cfg(any(target_os = "windows", target_os = "linux"))]
        {
            self.inner
                .picture(&participant_id, after, max_width, max_height)
                .map(|p| CallVideoFrame {
                    serial: p.serial,
                    width: p.width,
                    height: p.height,
                    rgba: p.rgba,
                })
        }
        #[cfg(not(any(target_os = "windows", target_os = "linux")))]
        {
            let _ = (participant_id, after, max_width, max_height);
            None
        }
    }

    /// Ends the media (leave the call itself with [`MatrixCall::leave`]). Not `close`: the
    /// bindings give every object a `close` that frees it.
    pub async fn disconnect(self: Arc<Self>) {
        #[cfg(any(target_os = "windows", target_os = "linux"))]
        {
            let media = self.clone();
            let _ = runtime::run(async move {
                media.inner.leave().await;
                Ok(())
            })
            .await;
        }
    }
}
