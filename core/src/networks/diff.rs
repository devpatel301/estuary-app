//! Turns two snapshots of a timeline into [`TimelineDiff`]s, for networks whose timelines are
//! rebuilt from storage rather than maintained as a diffable list (WhatsApp).

use crate::api::types::{TimelineDiff, TimelineItem};

/// Diffs from `old` to `new`, matching items by id. Handles the common cases incrementally (new
/// messages at the end, older ones at the start, edits and status changes anywhere, an insertion
/// or removal in between); anything bigger becomes a `Reset`.
pub(crate) fn diff_items(old: &[TimelineItem], new: &[TimelineItem]) -> Vec<TimelineDiff> {
    if old.is_empty() || new.is_empty() {
        return match (old.is_empty(), new.is_empty()) {
            (true, true) => Vec::new(),
            (false, true) => vec![TimelineDiff::Clear],
            _ => vec![TimelineDiff::Reset {
                items: new.to_vec(),
            }],
        };
    }
    let prefix = old
        .iter()
        .zip(new)
        .take_while(|(a, b)| a.id == b.id)
        .count();
    let suffix = old[prefix..]
        .iter()
        .rev()
        .zip(new[prefix..].iter().rev())
        .take_while(|(a, b)| a.id == b.id)
        .count();
    let removed = old.len() - prefix - suffix;
    let added = new.len() - prefix - suffix;
    if removed + added > new.len() / 2 + 8 {
        return vec![TimelineDiff::Reset {
            items: new.to_vec(),
        }];
    }

    let mut diffs = Vec::new();
    for _ in 0..removed {
        diffs.push(TimelineDiff::Remove {
            index: index(prefix),
        });
    }
    let inserted = &new[prefix..prefix + added];
    if suffix == 0 && !inserted.is_empty() {
        diffs.push(TimelineDiff::Append {
            items: inserted.to_vec(),
        });
    } else {
        for (offset, item) in inserted.iter().enumerate() {
            diffs.push(TimelineDiff::Insert {
                index: index(prefix + offset),
                item: item.clone(),
            });
        }
    }
    // Items kept in place whose content changed (edits, send state, date divider timestamps).
    let kept_new = (0..prefix).chain(new.len() - suffix..new.len());
    for i in kept_new {
        let old_index = if i < prefix {
            i
        } else {
            i + old.len() - new.len()
        };
        if old[old_index] != new[i] {
            diffs.push(TimelineDiff::Set {
                index: index(i),
                item: new[i].clone(),
            });
        }
    }
    diffs
}

fn index(i: usize) -> u32 {
    u32::try_from(i).unwrap_or(u32::MAX)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::api::types::TimelineItemContent;

    fn item(id: &str, ts: u64) -> TimelineItem {
        TimelineItem {
            id: id.to_owned(),
            content: TimelineItemContent::DateDivider { timestamp_ms: ts },
        }
    }

    fn apply(mut items: Vec<TimelineItem>, diffs: Vec<TimelineDiff>) -> Vec<TimelineItem> {
        for diff in diffs {
            match diff {
                TimelineDiff::Reset { items: all } => items = all,
                TimelineDiff::Append { items: more } => items.extend(more),
                TimelineDiff::Insert { index, item } => items.insert(index as usize, item),
                TimelineDiff::Set { index, item } => items[index as usize] = item,
                TimelineDiff::Remove { index } => {
                    items.remove(index as usize);
                }
                TimelineDiff::Clear => items.clear(),
                other => panic!("unexpected {other:?}"),
            }
        }
        items
    }

    fn check(old: Vec<TimelineItem>, new: Vec<TimelineItem>) -> Vec<TimelineDiff> {
        let diffs = diff_items(&old, &new);
        assert_eq!(apply(old, diffs.clone()), new);
        diffs
    }

    #[test]
    fn appends_prepends_edits_and_removes() {
        let base: Vec<_> = (0..20).map(|i| item(&i.to_string(), i)).collect();

        let mut appended = base.clone();
        appended.push(item("new", 99));
        assert!(matches!(
            check(base.clone(), appended)[..],
            [TimelineDiff::Append { .. }]
        ));

        let mut prepended = vec![item("old1", 0), item("old2", 0)];
        prepended.extend(base.clone());
        assert_eq!(check(base.clone(), prepended).len(), 2);

        let mut edited = base.clone();
        edited[5] = item("5", 500);
        assert!(matches!(
            check(base.clone(), edited)[..],
            [TimelineDiff::Set { index: 5, .. }]
        ));

        let mut removed = base.clone();
        removed.remove(7);
        assert!(matches!(
            check(base.clone(), removed)[..],
            [TimelineDiff::Remove { index: 7 }]
        ));

        let mut inserted = base.clone();
        inserted.insert(3, item("late", 3));
        check(base.clone(), inserted);

        let replaced: Vec<_> = (0..20).map(|i| item(&format!("x{i}"), i)).collect();
        assert!(matches!(
            check(base.clone(), replaced)[..],
            [TimelineDiff::Reset { .. }]
        ));

        assert!(matches!(check(base, vec![])[..], [TimelineDiff::Clear]));
        assert!(check(vec![], vec![]).is_empty());
    }
}
