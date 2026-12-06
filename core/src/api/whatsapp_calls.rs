//! WhatsApp calls in Estuary (1:1, voice and video): the core does the signalling, the relays, the
//! media encryption (whatsapp-rust) and encoding the microphone (libopus, the way WhatsApp does);
//! the app records the microphone and decodes and plays the other side (Opus, 16 kHz mono), and
//! encodes its camera and decodes the other side's (H.264). Offers ring through
//! [`EstuaryCore::subscribe_incoming_calls`], as an `IncomingCall` whose `event_id` is the call
//! id to answer or decline.

use std::sync::Arc;

use super::{EstuaryCore, task::TaskHandle, types::ChatRef};
use crate::{
    error::CoreError,
    networks::{
        Network,
        whatsapp::{
            WhatsAppNetwork,
            calls::{CallEnd, CallEvents, CallStatus, NativeCall, Picture, RingEnd},
        },
    },
    runtime,
};

fn whatsapp(network: &Arc<dyn Network>) -> Result<&WhatsAppNetwork, CoreError> {
    network
        .as_any()
        .downcast_ref::<WhatsAppNetwork>()
        .ok_or_else(|| CoreError::unsupported("only WhatsApp accounts have this"))
}

/// Why a WhatsApp call ended, when it wasn't just someone hanging up.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum WhatsAppCallEnd {
    /// The other side declined.
    Declined,
    /// Nobody answered.
    NoAnswer,
    /// The connection to WhatsApp's relay failed or was lost.
    ConnectionLost,
    /// The other side's app can't do this kind of call.
    Unsupported,
}

/// Where a WhatsApp call is.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum WhatsAppCallState {
    /// Our call rings at the other side.
    Ringing,
    /// Both sides are in the call: audio flows.
    Connected,
    Ended { reason: Option<WhatsAppCallEnd> },
}

/// How a WhatsApp call that rang here stopped ringing.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum WhatsAppRingEnd {
    /// The caller gave up (a missed call).
    Missed,
    /// Answered on another of the user's devices.
    AnsweredElsewhere,
    /// Declined on another of the user's devices.
    DeclinedElsewhere,
}

/// Hears a WhatsApp call's state, audio and video (on core threads: return quickly).
#[uniffi::export(foreign)]
pub trait WhatsAppCallListener: Send + Sync {
    fn on_state(&self, state: WhatsAppCallState);
    /// One Opus packet from the other side (16 kHz mono, usually 60 ms), to decode and play.
    fn on_audio(&self, packet: Vec<u8>);
    /// One picture from the other side's camera: an H.264 access unit (Annex-B), whether a
    /// decoder can start at it, and the degrees to turn it clockwise (0, 90, 180, 270).
    fn on_video(&self, data: Vec<u8>, keyframe: bool, rotation: u32);
    /// The camera's encoder must make a keyframe now.
    fn on_keyframe_needed(&self);
    /// The other side's camera went on or off.
    fn on_peer_video(&self, on: bool);
    /// Turning the camera on didn't work (the other side's app didn't take video): it's off.
    fn on_camera_refused(&self);
}

/// Told how a ringing WhatsApp call stopped ringing.
#[uniffi::export(foreign)]
pub trait WhatsAppRingListener: Send + Sync {
    fn on_ring_end(&self, end: WhatsAppRingEnd);
}

struct Events(Arc<dyn WhatsAppCallListener>);

impl CallEvents for Events {
    fn state(&self, state: CallStatus) {
        self.0.on_state(match state {
            CallStatus::Ringing => WhatsAppCallState::Ringing,
            CallStatus::Connected => WhatsAppCallState::Connected,
            CallStatus::Ended { reason } => WhatsAppCallState::Ended {
                reason: reason.map(|reason| match reason {
                    CallEnd::Declined => WhatsAppCallEnd::Declined,
                    CallEnd::NoAnswer => WhatsAppCallEnd::NoAnswer,
                    CallEnd::ConnectionLost => WhatsAppCallEnd::ConnectionLost,
                    CallEnd::Unsupported => WhatsAppCallEnd::Unsupported,
                }),
            },
        });
    }

    fn audio(&self, packet: Vec<u8>) {
        self.0.on_audio(packet);
    }

    fn video(&self, picture: Picture) {
        self.0
            .on_video(picture.data, picture.keyframe, u32::from(picture.rotation) * 90);
    }

    fn keyframe_needed(&self) {
        self.0.on_keyframe_needed();
    }

    fn peer_video(&self, on: bool) {
        self.0.on_peer_video(on);
    }

    fn camera_refused(&self) {
        self.0.on_camera_refused();
    }
}

/// A WhatsApp call this device is in. Feed it the microphone with [`Self::send_audio`] and the
/// camera with [`Self::send_video`]; it ends with [`Self::hang_up`] or from the other side (the
/// listener hears `Ended` either way).
#[derive(uniffi::Object)]
pub struct WhatsAppCall {
    call: Arc<NativeCall>,
}

#[uniffi::export]
impl WhatsAppCall {
    /// Microphone audio: 16 kHz mono 16-bit PCM, little-endian bytes, any length (60 ms, 1920
    /// bytes, makes one packet). Dropped until the other side answers.
    pub fn send_audio(&self, pcm: Vec<u8>) {
        let samples: Vec<i16> = pcm
            .as_chunks::<2>()
            .0
            .iter()
            .map(|b| i16::from_le_bytes(*b))
            .collect();
        self.call.send_audio(&samples);
    }

    /// One picture from the camera: an H.264 access unit (Annex-B, Constrained Baseline;
    /// keyframes with their SPS and PPS), upright, captured at `timestamp_us` (microseconds, any
    /// steady clock). `false` when it was dropped: make the next one a keyframe.
    pub fn send_video(&self, data: Vec<u8>, timestamp_us: u64) -> bool {
        // The 90 kHz RTP clock, wrapping.
        #[allow(clippy::cast_possible_truncation)]
        let timestamp = (timestamp_us.wrapping_mul(9) / 100) as u32;
        self.call.send_video(data, timestamp)
    }

    /// Turns our video on (a voice call becomes a video call) or off: the camera's, or the
    /// screen's pictures (sent the same way; WhatsApp only marks a shared screen in group calls).
    pub fn set_camera(&self, on: bool) {
        self.call.set_camera(on);
    }

    /// Asks the other side for a keyframe (the decoder lost pictures).
    pub fn request_keyframe(&self) {
        self.call.request_keyframe();
    }

    /// Ends the call; the other side sees it end.
    pub fn hang_up(&self) {
        self.call.hang_up();
    }
}

#[uniffi::export]
impl EstuaryCore {
    /// Calls the person of the direct WhatsApp chat `chat`; `video`: a video call (send the
    /// camera from the start). The listener hears it ring, connect and end. Fails if a WhatsApp
    /// call is going on already.
    pub async fn whatsapp_start_call(
        &self,
        chat: ChatRef,
        video: bool,
        listener: Arc<dyn WhatsAppCallListener>,
    ) -> Result<Arc<WhatsAppCall>, CoreError> {
        let shared = self.shared.clone();
        runtime::run(async move {
            let network = shared.accounts.get(&chat.account_id)?;
            let call = whatsapp(&network)?
                .start_call(&chat.id, video, Arc::new(Events(listener)))
                .await?;
            Ok(Arc::new(WhatsAppCall { call }))
        })
        .await
    }

    /// Answers the WhatsApp call `call_id` (an `IncomingCall`'s `event_id`) ringing in `chat`;
    /// `video`: with the camera on, when it's a video call (the other side's video shows either
    /// way).
    pub async fn whatsapp_answer_call(
        &self,
        chat: ChatRef,
        call_id: String,
        video: bool,
        listener: Arc<dyn WhatsAppCallListener>,
    ) -> Result<Arc<WhatsAppCall>, CoreError> {
        let shared = self.shared.clone();
        runtime::run(async move {
            let network = shared.accounts.get(&chat.account_id)?;
            let call = whatsapp(&network)?
                .answer_call(&call_id, video, Arc::new(Events(listener)))
                .await?;
            Ok(Arc::new(WhatsAppCall { call }))
        })
        .await
    }

    /// Declines the WhatsApp call `call_id` ringing in `chat`, so the caller stops ringing this
    /// device (their phone may go on ringing).
    pub async fn whatsapp_decline_call(
        &self,
        chat: ChatRef,
        call_id: String,
    ) -> Result<(), CoreError> {
        let shared = self.shared.clone();
        runtime::run(async move {
            let network = shared.accounts.get(&chat.account_id)?;
            whatsapp(&network)?.decline_call(&call_id).await
        })
        .await
    }

    /// Tells `listener` how the WhatsApp call `call_id` ringing in `chat` stops ringing: the
    /// caller gave up, or another of the user's devices answered or declined it. Nothing is told
    /// when it's answered or declined here; cancel the handle then.
    pub fn whatsapp_watch_ringing(
        &self,
        chat: ChatRef,
        call_id: String,
        listener: Arc<dyn WhatsAppRingListener>,
    ) -> Result<Arc<TaskHandle>, CoreError> {
        let network = self.shared.accounts.get(&chat.account_id)?;
        whatsapp(&network)?;
        Ok(TaskHandle::new(runtime::handle().spawn(async move {
            let Ok(account) = whatsapp(&network) else {
                return;
            };
            let end = account.ring_end(&call_id).await;
            listener.on_ring_end(match end {
                RingEnd::Missed => WhatsAppRingEnd::Missed,
                RingEnd::AnsweredElsewhere => WhatsAppRingEnd::AnsweredElsewhere,
                RingEnd::DeclinedElsewhere => WhatsAppRingEnd::DeclinedElsewhere,
            });
        })))
    }
}
