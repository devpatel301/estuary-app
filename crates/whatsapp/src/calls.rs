//! Native 1:1 voice calls (experimental; the app makes them opt-in). whatsapp-rust's voip runtime
//! does the signalling, the relays and the media encryption; the app records and plays the audio.
//! The microphone (16 kHz mono PCM from the app) is encoded here with libopus the way WhatsApp's
//! apps do it: one 60 ms SILK frame per packet, 24 kbit/s. (Android's own encoder makes 20 ms
//! frames, which WhatsApp receives but doesn't play.) Incoming audio is passed on as it comes:
//! 60 ms Opus packets, which Android's decoder plays.
//!
//! Offers ring through [`Network::incoming_calls`](estuary_base::networks::Network): an
//! `IncomingCall` whose `event_id` is the call id. [`WhatsAppNetwork::ring_end`] says how one
//! stopped ringing (unless it was answered or declined here). One call at a time; group calls and
//! video aren't supported (a video call is answered with voice only).

use std::{
    collections::HashMap,
    sync::{
        Arc, Mutex as StdMutex, Weak,
        atomic::{AtomicBool, Ordering},
    },
    time::Duration,
};

use bytes::Bytes;
use tokio::sync::{Notify, broadcast};
use tracing::{info, warn};
use whatsapp_rust::{
    Jid,
    types::call::{CallAction, IncomingCall as WaCall},
    voip::{AudioCodec, AudioFormat, CallEvent, CallHandle, EncodedAudioFrame},
    wacore::stanza::call::{
        REJECT_REASON_BUSY, TERMINATE_REASON_ACCEPTED_ELSEWHERE,
        TERMINATE_REASON_REJECTED_ELSEWHERE,
    },
};

use whatsapp_rust::voip::audio::{WA_FRAME_SAMPLES, WaOpusEncoder};

use super::{
    WhatsAppNetwork,
    call_log::CallEntry,
    locked, person_label,
};
use estuary_base::{
    api::types::{CallOutcome, ChatRef, IncomingCall, NetworkKind},
    error::CoreError,
};

/// How long an offer rings at most (the caller gives up sooner, WhatsApp rings ~45 s).
const RING_MS: u64 = 60_000;
/// Our own call ends unanswered after this.
const OUTGOING_RING: Duration = Duration::from_secs(50);
/// Microphone packets waiting to go out (60 ms each): any more and the newest are dropped.
const SEND_QUEUE: usize = 3;
/// Packets received, waiting for the app.
const PLAY_QUEUE: usize = 8;
/// WhatsApp's native Opus profile: 16 kHz, one packet per 60 ms.
const FORMAT: AudioFormat = AudioFormat::OPUS_16KHZ_60MS;

/// What the app hears about a call it's in (on core threads: return quickly).
pub trait CallEvents: Send + Sync {
    fn state(&self, state: CallStatus);
    /// One Opus packet from the other side (16 kHz mono), to decode and play.
    fn audio(&self, packet: Vec<u8>);
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum CallStatus {
    /// Our call rings at the other side.
    Ringing,
    /// Both sides are in the call.
    Connected,
    /// Over; `reason` says why when it wasn't just someone hanging up.
    Ended { reason: Option<CallEnd> },
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum CallEnd {
    /// The other side declined.
    Declined,
    /// Nobody answered.
    NoAnswer,
    /// The connection to WhatsApp's relay failed or was lost.
    ConnectionLost,
    /// The other side's app can't do this kind of call.
    Unsupported,
}

/// How an offer stopped ringing.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum RingEnd {
    /// The caller gave up.
    Missed,
    /// Answered on another of the user's devices.
    AnsweredElsewhere,
    /// Declined on another of the user's devices.
    DeclinedElsewhere,
}

/// Signalling about a call, for whoever follows it.
#[derive(Debug, Clone)]
enum Signal {
    Accepted(String),
    /// Declined (not just one device being busy).
    Rejected(String),
    Terminated {
        call_id: String,
        reason: Option<String>,
    },
    Missed(String),
    Elsewhere {
        call_id: String,
        accepted: bool,
    },
}

impl Signal {
    fn call_id(&self) -> &str {
        match self {
            Self::Accepted(id) | Self::Rejected(id) | Self::Missed(id) => id,
            Self::Terminated { call_id, .. } | Self::Elsewhere { call_id, .. } => call_id,
        }
    }
}

/// One account's calls.
pub(crate) struct Calls {
    /// Offers ringing now, by call id.
    ringing: StdMutex<HashMap<String, Arc<WaCall>>>,
    /// Offers, until their call is in its chat (see `call_log`), by call id.
    offered: StdMutex<HashMap<String, Offered>>,
    signals: broadcast::Sender<Signal>,
    offers: broadcast::Sender<IncomingCall>,
    /// A call is going on here.
    busy: Arc<AtomicBool>,
}

/// A call offered to the user, to put in its chat once it's over.
#[derive(Debug, Clone)]
struct Offered {
    chat: String,
    video: bool,
    at_ms: i64,
}

impl Offered {
    fn entry(self, call_id: &str, outcome: CallOutcome) -> CallEntry {
        CallEntry {
            call_id: call_id.to_owned(),
            caller: Some(self.chat.clone()),
            chat: self.chat,
            is_group: false,
            video: self.video,
            outcome,
            duration_secs: None,
            at_ms: self.at_ms,
        }
    }
}

/// What a call of ours puts in its chat when it's over.
struct LogTo {
    network: Weak<WhatsAppNetwork>,
    call_id: String,
    chat: String,
    /// The other person when they called; `None` for the user's own call.
    caller: Option<String>,
    video: bool,
    at_ms: i64,
}

impl Calls {
    pub(crate) fn new() -> Self {
        Self {
            ringing: StdMutex::new(HashMap::new()),
            offered: StdMutex::new(HashMap::new()),
            signals: broadcast::channel(32).0,
            offers: broadcast::channel(8).0,
            busy: Arc::new(AtomicBool::new(false)),
        }
    }

    pub(crate) fn offers(&self) -> broadcast::Receiver<IncomingCall> {
        self.offers.subscribe()
    }

    fn signal(&self, signal: Signal) {
        let _ = self.signals.send(signal);
    }

    /// Marks a call as going on; fails if one already is.
    fn claim(&self) -> Result<(), CoreError> {
        if self.busy.swap(true, Ordering::SeqCst) {
            return Err(CoreError::invalid_argument("already in a WhatsApp call"));
        }
        Ok(())
    }
}

impl WhatsAppNetwork {
    /// Call signalling from WhatsApp: offers ring, the rest goes to the calls following it.
    pub(crate) async fn on_call(&self, call: &WaCall) {
        let calls = &self.calls;
        if let CallAction::Transport {
            call_id,
            transport_message_type,
            p2p_cand_round,
            ..
        } = &call.action
        {
            info!(
                "WhatsApp call {call_id}: transport signal type {transport_message_type:?} round {p2p_cand_round:?}"
            );
        } else {
            info!(
                "WhatsApp call {}: {} signal (offline {})",
                call.action.call_id(),
                call.action.wire_tag(),
                call.offline
            );
        }
        match &call.action {
            CallAction::Offer {
                call_id,
                caller_pn,
                is_video,
                group_jid,
                ..
            } => {
                // Group calls aren't supported (WhatsApp's own history puts them in the group).
                if group_jid.is_some() || call.group.is_some() {
                    return;
                }
                let Ok(chat) = self.identity(&call.from, caller_pn.as_ref()).await else {
                    return;
                };
                let at_ms = call
                    .timestamp
                    .map_or_else(|| chrono::Utc::now().timestamp_millis(), |t| t.as_millis());
                locked(&calls.offered).insert(
                    call_id.clone(),
                    Offered {
                        chat: chat.clone(),
                        video: *is_video,
                        at_ms,
                    },
                );
                // An offer without our key can't be answered here.
                if call.offline || call.media().is_none() {
                    return;
                }
                if calls.busy.load(Ordering::SeqCst) {
                    info!("a WhatsApp call came in during another one; not ringing");
                    return;
                }
                let name = self.name_of(&chat).await;
                locked(&calls.ringing).insert(call_id.clone(), Arc::new(call.clone()));
                let now = u64::try_from(chrono::Utc::now().timestamp_millis()).unwrap_or(0);
                let _ = calls.offers.send(IncomingCall {
                    chat: ChatRef {
                        account_id: self.handle.id().to_string(),
                        network: NetworkKind::WhatsApp,
                        id: chat.clone(),
                    },
                    chat_name: name.clone(),
                    chat_avatar: Some(chat.clone()),
                    is_direct: true,
                    caller_id: chat,
                    caller_name: Some(name),
                    event_id: call_id.clone(),
                    ring: true,
                    video: *is_video,
                    expires_ms: now + RING_MS,
                });
            }
            CallAction::Accept { call_id, .. } => calls.signal(Signal::Accepted(call_id.clone())),
            CallAction::Reject {
                call_id, reason, ..
            } if reason.as_deref() != Some(REJECT_REASON_BUSY) => {
                calls.signal(Signal::Rejected(call_id.clone()));
            }
            CallAction::Terminate {
                call_id, reason, ..
            } => {
                locked(&calls.ringing).remove(call_id);
                calls.signal(Signal::Terminated {
                    call_id: call_id.clone(),
                    reason: reason.clone(),
                });
                // An offer that wasn't answered here.
                let offered = locked(&calls.offered).remove(call_id);
                if let Some(offered) = offered {
                    let outcome = match reason.as_deref() {
                        Some(TERMINATE_REASON_ACCEPTED_ELSEWHERE) => CallOutcome::AnsweredElsewhere,
                        Some(TERMINATE_REASON_REJECTED_ELSEWHERE) => CallOutcome::Declined,
                        _ => CallOutcome::Missed,
                    };
                    self.log_call(offered.entry(call_id, outcome)).await;
                }
            }
            _ => {}
        }
    }

    /// An offer stopped ringing: the caller gave up, or another of our devices took it (also
    /// offers replayed after this device was offline: missed). `from`: the caller, at `at_ms`.
    pub(crate) async fn on_ring_over(
        &self,
        call_id: &str,
        answered_elsewhere: Option<bool>,
        from: &Jid,
        at_ms: i64,
    ) {
        locked(&self.calls.ringing).remove(call_id);
        self.calls.signal(match answered_elsewhere {
            None => Signal::Missed(call_id.to_owned()),
            Some(accepted) => Signal::Elsewhere {
                call_id: call_id.to_owned(),
                accepted,
            },
        });
        let outcome = match answered_elsewhere {
            None => CallOutcome::Missed,
            Some(true) => CallOutcome::AnsweredElsewhere,
            Some(false) => CallOutcome::Declined,
        };
        let offered = locked(&self.calls.offered).remove(call_id);
        let offered = match offered {
            Some(offered) => offered,
            // Never seen ringing (it came while offline): the caller from the event.
            None => match self.identity(from, None).await {
                Ok(chat) => Offered {
                    chat,
                    video: false,
                    at_ms,
                },
                Err(_) => return,
            },
        };
        self.log_call(offered.entry(call_id, outcome)).await;
    }

    /// The name to show for the person `chat`.
    async fn name_of(&self, chat: &str) -> String {
        let listed = self.chats.borrow().as_ref().and_then(|chats| {
            chats
                .iter()
                .find(|c| c.chat.id == chat)
                .map(|c| c.name.clone())
        });
        if let Some(name) = listed.filter(|n| !n.is_empty()) {
            return name;
        }
        match self.store.contact_name(chat).await {
            Ok(Some(name)) => name,
            _ => person_label(None, chat),
        }
    }

    /// How the offer `call_id` stops ringing. Waits until it does (answering or declining it here
    /// doesn't count: stop waiting then).
    pub async fn ring_end(&self, call_id: &str) -> RingEnd {
        let mut signals = self.calls.signals.subscribe();
        if !locked(&self.calls.ringing).contains_key(call_id) {
            return RingEnd::Missed;
        }
        loop {
            let signal = match signals.recv().await {
                Ok(signal) => signal,
                Err(broadcast::error::RecvError::Lagged(_)) => continue,
                Err(broadcast::error::RecvError::Closed) => return RingEnd::Missed,
            };
            if signal.call_id() != call_id {
                continue;
            }
            match signal {
                Signal::Elsewhere { accepted: true, .. } => return RingEnd::AnsweredElsewhere,
                Signal::Elsewhere {
                    accepted: false, ..
                } => return RingEnd::DeclinedElsewhere,
                Signal::Terminated { reason, .. } => {
                    return match reason.as_deref() {
                        Some(TERMINATE_REASON_ACCEPTED_ELSEWHERE) => RingEnd::AnsweredElsewhere,
                        Some(TERMINATE_REASON_REJECTED_ELSEWHERE) => RingEnd::DeclinedElsewhere,
                        _ => RingEnd::Missed,
                    };
                }
                Signal::Missed(_) => return RingEnd::Missed,
                Signal::Accepted(_) | Signal::Rejected(_) => {}
            }
        }
    }

    /// Calls the person of the direct chat `chat_id`.
    pub async fn start_call(
        &self,
        chat_id: &str,
        events: Arc<dyn CallEvents>,
    ) -> Result<Arc<NativeCall>, CoreError> {
        let client = self.client()?;
        let peer: Jid = chat_id
            .parse()
            .map_err(|e| CoreError::invalid_argument(format!("not a WhatsApp id: {e}")))?;
        if !(peer.is_pn() || peer.is_lid()) {
            return Err(CoreError::unsupported("only people can be called"));
        }
        let encoder = new_encoder()?;
        self.calls.claim()?;
        // Before the offer goes out, so a quick answer isn't missed.
        let signals = self.calls.signals.subscribe();
        let (send, outgoing) = async_channel::bounded::<Bytes>(SEND_QUEUE);
        let (incoming, play) = async_channel::bounded::<EncodedAudioFrame>(PLAY_QUEUE);
        let started = client
            .voip()
            .call(&peer)
            .encoded_audio(FORMAT, outgoing, incoming)
            .start()
            .await;
        let handle = match started {
            Ok(handle) => handle,
            Err(e) => {
                self.calls.busy.store(false, Ordering::SeqCst);
                return Err(CoreError::network(format!("cannot start the call: {e}")));
            }
        };
        info!("WhatsApp call {} started", handle.call_id());
        let log = LogTo {
            network: self.me.clone(),
            call_id: handle.call_id().to_owned(),
            chat: chat_id.to_owned(),
            caller: None,
            video: false,
            at_ms: chrono::Utc::now().timestamp_millis(),
        };
        Ok(NativeCall::run(
            handle,
            log,
            encoder,
            send,
            play,
            signals,
            events,
            self.calls.busy.clone(),
            true,
        ))
    }

    /// Answers the offer `call_id` (it must still ring).
    pub async fn answer_call(
        &self,
        call_id: &str,
        events: Arc<dyn CallEvents>,
    ) -> Result<Arc<NativeCall>, CoreError> {
        let client = self.client()?;
        let offer = locked(&self.calls.ringing)
            .remove(call_id)
            .ok_or_else(|| CoreError::not_found("the call is over"))?;
        let encoder = new_encoder()?;
        self.calls.claim()?;
        let signals = self.calls.signals.subscribe();
        let (send, outgoing) = async_channel::bounded::<Bytes>(SEND_QUEUE);
        let (incoming, play) = async_channel::bounded::<EncodedAudioFrame>(PLAY_QUEUE);
        let started = client
            .voip()
            .accept(&offer)
            .encoded_audio(FORMAT, outgoing, incoming)
            .start()
            .await;
        let handle = match started {
            Ok(handle) => handle,
            Err(e) => {
                self.calls.busy.store(false, Ordering::SeqCst);
                return Err(CoreError::network(format!("cannot answer the call: {e}")));
            }
        };
        info!("WhatsApp call {} answered", handle.call_id());
        let offered = locked(&self.calls.offered).remove(call_id);
        let log = LogTo {
            network: self.me.clone(),
            call_id: call_id.to_owned(),
            chat: offered.as_ref().map_or_else(String::new, |o| o.chat.clone()),
            caller: offered.as_ref().map(|o| o.chat.clone()),
            video: offered.as_ref().is_some_and(|o| o.video),
            at_ms: offered.map_or_else(|| chrono::Utc::now().timestamp_millis(), |o| o.at_ms),
        };
        Ok(NativeCall::run(
            handle,
            log,
            encoder,
            send,
            play,
            signals,
            events,
            self.calls.busy.clone(),
            false,
        ))
    }

    /// Declines the offer `call_id`, so the caller stops ringing this device.
    pub async fn decline_call(&self, call_id: &str) -> Result<(), CoreError> {
        let Some(offer) = locked(&self.calls.ringing).remove(call_id) else {
            return Ok(());
        };
        self.client()?
            .voip()
            .reject(&offer)
            .await
            .map_err(|e| CoreError::network(format!("cannot decline the call: {e}")))?;
        let offered = locked(&self.calls.offered).remove(call_id);
        if let Some(offered) = offered {
            self.log_call(offered.entry(call_id, CallOutcome::Declined))
                .await;
        }
        Ok(())
    }
}

/// WhatsApp's own encoder settings (16 kHz, 60 ms, 24 kbit/s, voice, DTX).
fn new_encoder() -> Result<WaOpusEncoder, CoreError> {
    WaOpusEncoder::new()
        .map_err(|e| CoreError::unsupported(format!("cannot set up the call's audio: {e}")))
}

/// A call this device is in. [`Self::hang_up`] ends it; it also ends from the other side.
pub struct NativeCall {
    handle: CallHandle,
    log: LogTo,
    send: async_channel::Sender<Bytes>,
    /// The microphone's encoder, and samples waiting for a whole packet.
    encoder: StdMutex<(WaOpusEncoder, Vec<i16>)>,
    /// Audio goes out (the other side answered).
    live: AtomicBool,
    /// Packets handed to the call (for the log).
    sent: std::sync::atomic::AtomicU64,
    hang_up: Notify,
    busy: Arc<AtomicBool>,
}

impl NativeCall {
    #[allow(clippy::too_many_arguments)]
    fn run(
        handle: CallHandle,
        log: LogTo,
        encoder: WaOpusEncoder,
        send: async_channel::Sender<Bytes>,
        play: async_channel::Receiver<EncodedAudioFrame>,
        signals: broadcast::Receiver<Signal>,
        events: Arc<dyn CallEvents>,
        busy: Arc<AtomicBool>,
        outgoing: bool,
    ) -> Arc<Self> {
        let call = Arc::new(Self {
            handle,
            log,
            send,
            encoder: StdMutex::new((encoder, Vec::with_capacity(WA_FRAME_SAMPLES * 2))),
            live: AtomicBool::new(!outgoing),
            sent: std::sync::atomic::AtomicU64::new(0),
            hang_up: Notify::new(),
            busy,
        });
        estuary_base::runtime::handle().spawn(call.clone().drive(play, signals, events, outgoing));
        call
    }

    /// Microphone audio: 16 kHz mono 16-bit PCM, any length (encoded once 60 ms are in). Dropped
    /// until the other side answers, and when the network can't keep up.
    pub fn send_audio(&self, pcm: &[i16]) {
        let mut encoder = locked(&self.encoder);
        let (opus, pending) = &mut *encoder;
        if !self.live.load(Ordering::Relaxed) {
            pending.clear();
            return;
        }
        pending.extend_from_slice(pcm);
        while pending.len() >= WA_FRAME_SAMPLES {
            let packet = opus.encode(&pending[..WA_FRAME_SAMPLES]);
            pending.drain(..WA_FRAME_SAMPLES);
            let packet = match packet {
                Ok(packet) => packet,
                Err(e) => {
                    warn!("cannot encode the microphone: {e}");
                    continue;
                }
            };
            let (len, toc) = (packet.len(), packet.first().copied().unwrap_or(0));
            if self.send.try_send(Bytes::from(packet)).is_ok()
                && self.sent.fetch_add(1, Ordering::Relaxed) < 3
            {
                info!("WhatsApp call: packet out: {len} bytes, TOC {toc:#04x}");
            }
        }
    }

    /// Ends the call; the other side sees it end. The listener hears `Ended` once it is.
    pub fn hang_up(&self) {
        self.hang_up.notify_one();
    }

    /// Follows the call until it ends, passing on its audio and how it goes.
    async fn drive(
        self: Arc<Self>,
        play: async_channel::Receiver<EncodedAudioFrame>,
        mut signals: broadcast::Receiver<Signal>,
        events: Arc<dyn CallEvents>,
        outgoing: bool,
    ) {
        let call_id = self.handle.call_id().to_owned();
        let Some(mut media) = self.handle.take_events() else {
            warn!("WhatsApp call {call_id}: its events were taken already");
            return;
        };
        let mut answered = !outgoing;
        // When both sides were in it, for how long it lasted.
        let mut connected_at = (!outgoing).then(std::time::Instant::now);
        let (mut media_open, mut play_open) = (true, true);
        events.state(if outgoing {
            CallStatus::Ringing
        } else {
            CallStatus::Connected
        });
        let unanswered = tokio::time::sleep(OUTGOING_RING);
        tokio::pin!(unanswered);
        // How the media goes, logged every few seconds (counts only, no content).
        let mut report = tokio::time::interval(Duration::from_secs(5));
        let (mut opus, mut other, mut sent_before) = (0u64, 0u64, 0u64);
        // The other side's RTCP: whether it gets our audio (the highest packet it has had from us).
        let (mut rtcp, mut their_view) = (0u64, String::new());
        // Why it ended, and whether the other side ended it (then there's nobody to tell).
        let (reason, by_them) = loop {
            tokio::select! {
                signal = signals.recv() => match signal {
                    Ok(signal) if signal.call_id() == call_id => match signal {
                        Signal::Accepted(_) if !answered => {
                            info!("WhatsApp call {call_id} answered by the other side");
                            answered = true;
                            connected_at = Some(std::time::Instant::now());
                            self.live.store(true, Ordering::Relaxed);
                            events.state(CallStatus::Connected);
                        }
                        Signal::Rejected(_) => break (Some(CallEnd::Declined), true),
                        Signal::Terminated { .. } => break (None, true),
                        _ => {}
                    },
                    Ok(_) | Err(broadcast::error::RecvError::Lagged(_)) => {}
                    Err(broadcast::error::RecvError::Closed) => break (None, false),
                },
                event = media.recv(), if media_open => match event {
                    Ok(CallEvent::AudioFormatMismatch { expected_rate, received_rates }) => {
                        warn!("WhatsApp call {call_id}: audio mismatch, {expected_rate} vs {received_rates:?}");
                        break (Some(CallEnd::Unsupported), false)
                    }
                    Ok(CallEvent::RelayAllocated) => info!("WhatsApp call {call_id}: relay allocated"),
                    Ok(
                        CallEvent::RelayAllocateFailed(_)
                        | CallEvent::RelayAllocateTimedOut
                        | CallEvent::RelayReconnectTimedOut,
                    ) => {
                        warn!("WhatsApp call {call_id}: relay failed: {event:?}");
                        break (Some(CallEnd::ConnectionLost), false)
                    }
                    Ok(CallEvent::OutboundMediaDropped { packets, .. }) => {
                        warn!("WhatsApp call {call_id}: {packets} packets dropped going out");
                    }
                    Ok(CallEvent::RtcpReceived { packet_types, report_blocks, reports_audio, .. }) => {
                        rtcp += 1;
                        their_view = format!(
                            "types {packet_types:?}, audio {reports_audio}, blocks {:?}",
                            report_blocks
                                .iter()
                                .map(|b| (b.extended_highest_sequence, b.cumulative_lost, b.fraction_lost))
                                .collect::<Vec<_>>()
                        );
                    }
                    Ok(_) => {}
                    Err(_) => media_open = false,
                },
                frame = play.recv(), if play_open => match frame {
                    // A peer that still sends MLOW can't be played (no MLOW decoder here).
                    Ok(frame) if frame.codec == AudioCodec::Opus => {
                        opus += 1;
                        if opus <= 3 {
                            info!(
                                "WhatsApp call {call_id}: packet in: {} bytes, TOC {:#04x}, PT {}",
                                frame.data.len(),
                                frame.data.first().copied().unwrap_or(0),
                                frame.payload_type
                            );
                        }
                        events.audio(frame.data.to_vec());
                    }
                    Ok(_) => other += 1,
                    Err(_) => play_open = false,
                },
                () = self.handle.wait_ended() => {
                    break (if answered { None } else { Some(CallEnd::ConnectionLost) }, false)
                }
                () = self.hang_up.notified() => break (None, false),
                () = &mut unanswered, if !answered => break (Some(CallEnd::NoAnswer), false),
                _ = report.tick() => {
                    let sent = self.sent.load(Ordering::Relaxed);
                    info!(
                        "WhatsApp call {call_id}: received {opus} Opus + {other} other packets, sent {} (+{}); RTCP in {rtcp}: {their_view}",
                        sent,
                        sent - sent_before
                    );
                    sent_before = sent;
                }
            }
        };
        self.live.store(false, Ordering::Relaxed);
        if by_them {
            self.handle.hangup_local().await;
        } else {
            let outcome = self.handle.terminate().await;
            info!("WhatsApp call {call_id}: hung up ({outcome:?})");
        }
        self.busy.store(false, Ordering::SeqCst);
        info!("WhatsApp call {call_id} ended ({reason:?})");
        events.state(CallStatus::Ended { reason });
        // In its chat.
        let outcome = match (connected_at, reason) {
            (Some(_), _) => CallOutcome::Answered,
            (None, Some(CallEnd::Declined)) => CallOutcome::Declined,
            (None, Some(CallEnd::NoAnswer) | None) => CallOutcome::Missed,
            (None, Some(CallEnd::ConnectionLost | CallEnd::Unsupported)) => CallOutcome::Failed,
        };
        if let Some(network) = self.log.network.upgrade()
            && !self.log.chat.is_empty()
        {
            network
                .log_call(CallEntry {
                    call_id: self.log.call_id.clone(),
                    chat: self.log.chat.clone(),
                    is_group: false,
                    caller: self.log.caller.clone(),
                    video: self.log.video,
                    outcome,
                    duration_secs: connected_at
                        .map(|t| u32::try_from(t.elapsed().as_secs()).unwrap_or(u32::MAX)),
                    at_ms: self.log.at_ms,
                })
                .await;
        }
    }
}

#[cfg(test)]
mod tests {
    /// The relay handshake (rtc-dtls) only takes Ed25519, ECDSA P-256 or RSA keys, and makes its
    /// certificate with rcgen's default key: that default must stay one of them (rcgen 0.14.11
    /// switched to P-384, and no call connected).
    #[test]
    fn relay_certificates_get_a_key_the_handshake_takes() {
        let key = rcgen::KeyPair::generate().expect("a key");
        assert!(key.is_compatible(&rcgen::PKCS_ECDSA_P256_SHA256));
    }
}
