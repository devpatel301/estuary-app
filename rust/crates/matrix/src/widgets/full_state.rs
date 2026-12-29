//! The room's whole state, for a running widget. The SDK's widget driver reads state from the
//! store, and with sliding sync the store holds only the few types matrix-sdk-ui asks for (name,
//! topic, power levels and the like, members lazily): a widget's own state (a whiteboard's, a
//! poll board's) and most members are missing, and widgets that wait for theirs never start.
//!
//! So when a widget opens, the room's state is fetched from the server (not in rooms of more than
//! [`super::MAX_FETCH_MEMBERS`] members) and kept current from the live sync while it runs, and
//! two of the driver's messages are completed from it on their way to the widget: the first
//! `update_state` after capabilities are negotiated (the state the widget may read), and replies
//! to its state reads (`read_events` with a `state_key`). Only events the widget's granted
//! capabilities cover are added, and only those the driver's own answer lacks.
//!
//! The driver likewise says only of those few types that they changed (it takes the sync's state
//! section for that). Others come in the timeline, and here they're told to the widget as the
//! same `update_state`: without it, a widget went on with state from when it was opened (Estuary's
//! own games jumped back to where they'd been). After a gap in the sync the state is fetched again,
//! and the widget is told what changed in it.

use std::{
    collections::{HashMap, HashSet},
    sync::{Mutex, MutexGuard, PoisonError},
    time::Duration,
};

use serde_json::Value;
use tokio::sync::watch;

/// (type, state key).
type StateKey = (String, String);

/// How long the first answers wait for the fetch (it starts when the widget opens, well before).
const WAIT: Duration = Duration::from_secs(8);

pub(super) struct FullState {
    room_id: String,
    known: Mutex<Known>,
    /// Whether the first fetch is over, however it went.
    fetched: watch::Sender<bool>,
}

#[derive(Default)]
struct Known {
    events: HashMap<StateKey, Value>,
    /// What the live sync brought while a fetch is on its way.
    live: HashSet<StateKey>,
    /// The capabilities granted at the last negotiation.
    granted: Vec<String>,
    /// Whether the next `update_state` is the first after a negotiation: what's known goes with it.
    initial: bool,
    /// Whether that one has gone: from then on the widget is told of each change.
    told: bool,
}

/// What a sync's timeline changed.
#[derive(Default, Debug, PartialEq)]
pub(super) struct Changed {
    /// For the widget.
    pub(super) events: Vec<Value>,
    /// Whether something older than what's known came: the server has to say what holds.
    pub(super) unclear: bool,
}

impl FullState {
    pub(super) fn new(room_id: String) -> Self {
        Self { room_id, known: Mutex::new(Known::default()), fetched: watch::channel(false).0 }
    }

    fn known(&self) -> MutexGuard<'_, Known> {
        self.known.lock().unwrap_or_else(PoisonError::into_inner)
    }

    /// A fetch starts: what comes live from now on may be newer than what it brings.
    pub(super) fn fetching(&self) {
        self.known().live.clear();
    }

    /// A fetch's result (`None`: it failed, or the room is too big): what it changed, for the widget.
    pub(super) fn set_fetched(&self, events: Option<Vec<Value>>) -> Vec<Value> {
        let mut known = self.known();
        let known = &mut *known;
        let mut changed = Vec::new();
        for event in events.into_iter().flatten() {
            let Some(key) = key_of(&event) else {
                continue;
            };
            if let Some(old) = known.events.get(&key)
                && (id_of(old) == id_of(&event) || (known.live.contains(&key) && sent_at(old) >= sent_at(&event)))
            {
                continue;
            }
            let event = self.with_room(event);
            if known.told && granted_covers(&known.granted, &key) {
                changed.push(event.clone());
            }
            known.events.insert(key, event);
        }
        self.fetched.send_replace(true);
        changed
    }

    /// State events the driver tells the widget of itself (the sync's state section).
    pub(super) fn update(&self, events: impl IntoIterator<Item = Value>) {
        let mut known = self.known();
        for event in events {
            if let Some(key) = key_of(&event) {
                known.live.insert(key.clone());
                known.events.insert(key, self.with_room(event));
            }
        }
    }

    /// State events of the sync's timeline, in order. The sync can bring old ones again.
    pub(super) fn timeline(&self, events: impl IntoIterator<Item = Value>) -> Changed {
        let mut known = self.known();
        let known = &mut *known;
        let mut changed = Changed::default();
        for event in events {
            let Some(key) = key_of(&event) else {
                continue;
            };
            if let Some(old) = known.events.get(&key) {
                if id_of(old) == id_of(&event) {
                    continue;
                }
                if sent_at(old) > sent_at(&event) {
                    changed.unclear = true;
                    continue;
                }
            }
            let event = self.with_room(event);
            if known.told && granted_covers(&known.granted, &key) {
                changed.events.push(event.clone());
            }
            known.live.insert(key.clone());
            known.events.insert(key, event);
        }
        changed
    }

    /// What the user granted at a negotiation: its state follows in the next `update_state`.
    pub(super) fn negotiated(&self, granted: &[String]) {
        let mut known = self.known();
        known.granted = granted.to_vec();
        known.initial = true;
        known.told = false;
    }

    /// The driver's `message` for the widget, completed if it's one of the two this is for.
    pub(super) async fn complete(&self, message: String) -> String {
        let Ok(value) = serde_json::from_str::<Value>(&message) else {
            return message;
        };
        let kind = match kind_of(&value) {
            Some(Kind::Update) if std::mem::take(&mut self.known().initial) => Kind::Update,
            Some(Kind::Read) => Kind::Read,
            _ => return message,
        };
        let mut ready = self.fetched.subscribe();
        let _ = tokio::time::timeout(WAIT, ready.wait_for(|fetched| *fetched)).await;
        let mut known = self.known();
        // Under the same lock as the changes: each is in here, or told after it.
        if kind == Kind::Update {
            known.told = true;
        }
        filled(value, kind, &known.events, &known.granted).unwrap_or(message)
    }

    fn with_room(&self, mut event: Value) -> Value {
        if let Value::Object(fields) = &mut event {
            fields.entry("room_id").or_insert_with(|| Value::String(self.room_id.clone()));
        }
        event
    }
}

fn id_of(event: &Value) -> Option<&str> {
    event.get("event_id").and_then(Value::as_str)
}

fn sent_at(event: &Value) -> u64 {
    event.get("origin_server_ts").and_then(Value::as_u64).unwrap_or_default()
}

#[derive(Clone, Copy, PartialEq, Debug)]
enum Kind {
    /// The driver pushing state (`update_state`, toWidget).
    Update,
    /// The driver's reply to a state read (`read_events` with a `state_key`).
    Read,
}

fn kind_of(message: &Value) -> Option<Kind> {
    let api = message.get("api").and_then(Value::as_str)?;
    let action = message.get("action").and_then(Value::as_str)?;
    match (api, action) {
        ("toWidget", "update_state") if message.get("response").is_none() => Some(Kind::Update),
        ("fromWidget", "org.matrix.msc2876.read_events")
            if message.pointer("/data/state_key").is_some() && message.pointer("/response/events").is_some() =>
        {
            Some(Kind::Read)
        }
        _ => None,
    }
}

fn key_of(event: &Value) -> Option<StateKey> {
    Some((
        event.get("type").and_then(Value::as_str)?.to_owned(),
        event.get("state_key").and_then(Value::as_str)?.to_owned(),
    ))
}

/// A granted capability to read state: its type, and its state key if it's for one only.
fn state_filter(capability: &str) -> Option<(&str, Option<&str>)> {
    let rest = capability.strip_prefix("org.matrix.msc2762.receive.state_event:")?;
    Some(match rest.split_once('#') {
        Some((kind, key)) => (kind, Some(key)),
        None => (rest, None),
    })
}

pub(super) fn granted_covers(granted: &[String], (kind, key): &StateKey) -> bool {
    granted
        .iter()
        .filter_map(|capability| state_filter(capability))
        .any(|(granted_kind, granted_key)| granted_kind == kind && granted_key.is_none_or(|k| k == key))
}

/// `message` with the events it lacks added; `None` if it's not as expected.
fn filled(mut message: Value, kind: Kind, events: &HashMap<StateKey, Value>, granted: &[String]) -> Option<String> {
    let wanted: Box<dyn Fn(&StateKey) -> bool + '_> = match kind {
        Kind::Update => Box::new(|key| granted_covers(granted, key)),
        Kind::Read => {
            let kind = message.pointer("/data/type").and_then(Value::as_str)?.to_owned();
            let state_key = message.pointer("/data/state_key")?.clone();
            Box::new(move |key: &StateKey| {
                key.0 == kind
                    && match &state_key {
                        Value::Bool(true) => true,
                        Value::String(wanted) => &key.1 == wanted,
                        _ => false,
                    }
                    && granted_covers(granted, key)
            })
        }
    };
    let list = match kind {
        Kind::Update => message.pointer_mut("/data/state")?,
        Kind::Read => message.pointer_mut("/response/events")?,
    }
    .as_array_mut()?;
    let present: Vec<StateKey> = list.iter().filter_map(key_of).collect();
    let mut missing: Vec<(&StateKey, &Value)> =
        events.iter().filter(|(key, _)| !present.contains(key) && wanted(key)).collect();
    // A stable order (by type, then state key).
    missing.sort_by(|a, b| a.0.cmp(b.0));
    list.extend(missing.into_iter().map(|(_, event)| event.clone()));
    Some(message.to_string())
}

#[cfg(test)]
mod tests {
    use serde_json::json;

    use super::*;

    fn server() -> HashMap<StateKey, Value> {
        let mut events = HashMap::new();
        for (kind, key) in [("net.nordeck.whiteboard", "board"), ("m.room.member", "@a:x"), ("m.room.member", "@b:x"), ("m.room.topic", "")] {
            events.insert((kind.to_owned(), key.to_owned()), json!({ "type": kind, "state_key": key, "content": {} }));
        }
        events
    }

    #[test]
    fn the_first_update_gets_what_the_widget_may_read() {
        let granted = vec![
            "org.matrix.msc2762.receive.state_event:net.nordeck.whiteboard".to_owned(),
            "org.matrix.msc2762.receive.state_event:m.room.member#@a:x".to_owned(),
        ];
        // The store had one member already.
        let update = json!({ "api": "toWidget", "action": "update_state", "requestId": "1", "widgetId": "w",
            "data": { "state": [ { "type": "m.room.member", "state_key": "@a:x", "content": { "store": true } } ] } });
        assert_eq!(kind_of(&update), Some(Kind::Update));
        let out: Value = serde_json::from_str(&filled(update, Kind::Update, &server(), &granted).unwrap()).unwrap();
        let state = out["data"]["state"].as_array().unwrap();
        let keys: Vec<(&str, &str)> = state.iter().map(|e| (e["type"].as_str().unwrap(), e["state_key"].as_str().unwrap())).collect();
        // The store's own kept; the whiteboard added; @b and the topic weren't granted.
        assert_eq!(keys, vec![("m.room.member", "@a:x"), ("net.nordeck.whiteboard", "board")]);
        assert_eq!(state[0]["content"]["store"], true);
    }

    #[test]
    fn state_reads_get_what_they_asked_for_and_may_have() {
        let granted = vec!["org.matrix.msc2762.receive.state_event:m.room.member".to_owned()];
        let read = json!({ "api": "fromWidget", "action": "org.matrix.msc2876.read_events", "requestId": "2", "widgetId": "w",
            "data": { "type": "m.room.member", "state_key": true }, "response": { "events": [] } });
        assert_eq!(kind_of(&read), Some(Kind::Read));
        let out: Value = serde_json::from_str(&filled(read, Kind::Read, &server(), &granted).unwrap()).unwrap();
        assert_eq!(out["response"]["events"].as_array().unwrap().len(), 2);
        // One key only.
        let one = json!({ "api": "fromWidget", "action": "org.matrix.msc2876.read_events",
            "data": { "type": "m.room.member", "state_key": "@b:x" }, "response": { "events": [] } });
        let out: Value = serde_json::from_str(&filled(one, Kind::Read, &server(), &granted).unwrap()).unwrap();
        assert_eq!(out["response"]["events"][0]["state_key"], "@b:x");
        // Not granted: nothing added. A refused read (an error, no events) isn't touched.
        let topic = json!({ "api": "fromWidget", "action": "org.matrix.msc2876.read_events",
            "data": { "type": "m.room.topic", "state_key": "" }, "response": { "events": [] } });
        let out: Value = serde_json::from_str(&filled(topic, Kind::Read, &server(), &granted).unwrap()).unwrap();
        assert!(out["response"]["events"].as_array().unwrap().is_empty());
        let refused = json!({ "api": "fromWidget", "action": "org.matrix.msc2876.read_events",
            "data": { "type": "m.room.topic", "state_key": "" }, "response": { "error": { "message": "no" } } });
        assert_eq!(kind_of(&refused), None);
    }

    fn board(id: &str, ts: u64) -> Value {
        json!({ "type": "chat.estuary.widget.ludo", "state_key": "w", "event_id": id, "origin_server_ts": ts, "content": {} })
    }

    fn ids(events: &[Value]) -> Vec<&str> {
        events.iter().filter_map(id_of).collect()
    }

    /// A widget that may read one type, up to its first `update_state` (whose events are returned).
    async fn opened(full: &FullState) -> Vec<Value> {
        full.negotiated(&["org.matrix.msc2762.receive.state_event:chat.estuary.widget.ludo#w".to_owned()]);
        let first = json!({ "api": "toWidget", "action": "update_state", "requestId": "1", "widgetId": "w", "data": { "state": [] } });
        let sent: Value = serde_json::from_str(&full.complete(first.to_string()).await).unwrap();
        sent["data"]["state"].as_array().unwrap().clone()
    }

    #[tokio::test]
    async fn a_running_widget_is_told_of_state_the_sync_doesnt_ask_for() {
        let full = FullState::new("!r:x".to_owned());
        full.fetching();
        assert!(full.set_fetched(Some(vec![board("$1", 10)])).is_empty());
        // Before the widget has its first state, that carries the change.
        assert_eq!(full.timeline([board("$2", 20)]), Changed::default());
        assert_eq!(ids(&opened(&full).await), vec!["$2"]);

        let changed = full.timeline([board("$3", 30), board("$4", 40)]);
        assert_eq!((ids(&changed.events), changed.unclear), (vec!["$3", "$4"], false));
        assert_eq!(changed.events[0]["room_id"], "!r:x");
        // The sync brings the last few again: nothing changes, and the server is asked.
        let again = full.timeline([board("$3", 30), board("$4", 40)]);
        assert_eq!((again.events, again.unclear), (vec![], true));
        // What the widget may not read stays here; so does what the driver tells it itself.
        let other = json!({ "type": "m.room.topic", "state_key": "", "event_id": "$t", "origin_server_ts": 50, "content": {} });
        assert_eq!(full.timeline([other]), Changed::default());
        full.update([board("$5", 50)]);
        assert_eq!(full.timeline([board("$5", 50)]), Changed::default());
    }

    #[tokio::test]
    async fn after_a_gap_the_widget_is_told_what_it_missed() {
        let full = FullState::new("!r:x".to_owned());
        full.fetching();
        full.set_fetched(Some(vec![board("$1", 10)]));
        opened(&full).await;
        full.fetching();
        assert_eq!(ids(&full.set_fetched(Some(vec![board("$2", 20)]))), vec!["$2"]);
        assert!(full.set_fetched(Some(vec![board("$2", 20)])).is_empty());
        // What came live while the fetch was on its way is newer; and a failed one changes nothing.
        full.fetching();
        assert_eq!(ids(&full.timeline([board("$3", 30)]).events), vec!["$3"]);
        assert!(full.set_fetched(Some(vec![board("$2", 20)])).is_empty());
        full.fetching();
        assert!(full.set_fetched(None).is_empty());
        // Otherwise what the server says holds, also when it was sent earlier (another won).
        full.fetching();
        assert_eq!(ids(&full.set_fetched(Some(vec![board("$0", 5)]))), vec!["$0"]);
    }
}
