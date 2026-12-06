//! WhatsApp voice calls in Estuary (experimental, 1:1, voice only): the core does the signalling,
//! the relays, the media encryption (whatsapp-rust) and encoding the microphone (libopus, the way
//! WhatsApp does); the app records the microphone and decodes and plays the other side (Opus,
//! 16 kHz mono). Offers ring through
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
            calls::{CallEnd, CallEvents, CallStatus, NativeCall, RingEnd},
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

/// Hears a WhatsApp call's state and audio (on core threads: return quickly).
#[uniffi::export(foreign)]
pub trait WhatsAppCallListener: Send + Sync {
    fn on_state(&self, state: WhatsAppCallState);
    /// One Opus packet from the other side (16 kHz mono, usually 60 ms), to decode and play.
    fn on_audio(&self, packet: Vec<u8>);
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
}

/// A WhatsApp call this device is in. Feed it the microphone with [`Self::send_audio`]; it ends
/// with [`Self::hang_up`] or from the other side (the listener hears `Ended` either way).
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
            .chunks_exact(2)
            .map(|b| i16::from_le_bytes([b[0], b[1]]))
            .collect();
        self.call.send_audio(&samples);
    }

    /// Ends the call; the other side sees it end.
    pub fn hang_up(&self) {
        self.call.hang_up();
    }
}

#[uniffi::export]
impl EstuaryCore {
    /// Calls the person of the direct WhatsApp chat `chat` (voice). The listener hears it ring,
    /// connect and end. Fails if a WhatsApp call is going on already.
    pub async fn whatsapp_start_call(
        &self,
        chat: ChatRef,
        listener: Arc<dyn WhatsAppCallListener>,
    ) -> Result<Arc<WhatsAppCall>, CoreError> {
        let shared = self.shared.clone();
        runtime::run(async move {
            let network = shared.accounts.get(&chat.account_id)?;
            let call = whatsapp(&network)?
                .start_call(&chat.id, Arc::new(Events(listener)))
                .await?;
            Ok(Arc::new(WhatsAppCall { call }))
        })
        .await
    }

    /// Answers the WhatsApp call `call_id` (an `IncomingCall`'s `event_id`) ringing in `chat`,
    /// with voice.
    pub async fn whatsapp_answer_call(
        &self,
        chat: ChatRef,
        call_id: String,
        listener: Arc<dyn WhatsAppCallListener>,
    ) -> Result<Arc<WhatsAppCall>, CoreError> {
        let shared = self.shared.clone();
        runtime::run(async move {
            let network = shared.accounts.get(&chat.account_id)?;
            let call = whatsapp(&network)?
                .answer_call(&call_id, Arc::new(Events(listener)))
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
