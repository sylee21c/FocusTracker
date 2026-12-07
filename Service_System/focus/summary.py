from collections import defaultdict

from django.utils import timezone


def union_intervals(intervals):
    merged = []
    for start, end in sorted(intervals):
        if end <= start:
            continue
        if merged and start <= merged[-1][1]:
            merged[-1] = (merged[-1][0], max(end, merged[-1][1]))
        else:
            merged.append((start, end))
    return merged


def seconds(intervals):
    return sum((end - start).total_seconds() for start, end in union_intervals(intervals))


def timeline_ranges(start, end, spans):
    """Produce chronological, non-overlapping ranges with display priority."""
    if end <= start:
        return []
    changes = defaultdict(list, {start: [], end: []})
    for index, (left, right, kind, event_id) in enumerate(spans):
        changes[left].append((kind, index, event_id, True))
        changes[right].append((kind, index, event_id, False))
    active = {'pause': {}, 'absence': {}, 'application': {}}
    result = []
    previous = start
    for stamp, updates in sorted(changes.items()):
        if stamp > previous:
            kind = next((name for name in active if active[name]), 'focus')
            event_id = next(iter(active.get(kind, {}).values()), None)
            if result and result[-1][2:] == (kind, event_id):
                result[-1] = (result[-1][0], stamp, kind, event_id)
            else:
                result.append((previous, stamp, kind, event_id))
        for kind, index, event_id, begins in updates:
            if begins:
                active[kind][index] = event_id
            else:
                active[kind].pop(index, None)
        previous = stamp
    return result


def summary(session, now=None, *, include_timeline=False):
    end = session.ended_at or now or timezone.now()
    pauses = union_intervals([
        (max(p.started_at, session.started_at), min(p.ended_at or end, end))
        for p in session.pauses.all()])
    totals = {}
    open_events = {}
    excluded = list(pauses)
    spans = [(left, right, 'pause', None) for left, right in pauses] if include_timeline else None
    for kind in ('absence', 'application'):
        intervals = []
        count = 0
        for event in session.events.all():
            if event.kind != kind:
                continue
            start = max(event.started_at, session.started_at)
            stop = min(event.ended_at or end, end)
            if event.ended_at is None:
                # A manual pause ends a live observation even if the edge's close is still queued.
                stop = min(stop, next((left for left, right in pauses if right > start), end))
                if stop == end and start < stop:
                    open_events[kind] = event
            pieces = [(start, stop)] if stop > start else []
            for pause_start, pause_end in pauses:
                remaining = []
                for left, right in pieces:
                    if pause_end <= left or pause_start >= right:
                        remaining.append((left, right))
                    else:
                        if left < pause_start:
                            remaining.append((left, pause_start))
                        if pause_end < right:
                            remaining.append((pause_end, right))
                pieces = remaining
            if pieces:
                count += 1
                intervals.extend(pieces)
                if spans is not None:
                    spans.extend((left, right, kind, str(event.id)) for left, right in pieces)
        totals[kind] = {'seconds': round(seconds(intervals), 1), 'count': count}
        excluded.extend(intervals)
    elapsed = max(0, (end - session.started_at).total_seconds())
    if session.state != 'running':
        focus_status = session.state
    elif 'absence' in open_events:
        focus_status = 'absence'
    elif 'application' in open_events:
        focus_status = 'application'
    else:
        focus_status = 'focused'
    result = {
        'elapsed_seconds': round(elapsed, 1),
        'pause_seconds': round(seconds(pauses), 1),
        'focus_seconds': round(max(0, elapsed - seconds(excluded)), 1),
        'focus_status': focus_status,
        'focus_app': open_events['application'].app_name if focus_status == 'application' else '',
        **totals,
    }
    if spans is not None:
        result['timeline'] = [
            {'start': left, 'end': right, 'kind': kind, 'event_id': event_id}
            for left, right, kind, event_id in timeline_ranges(session.started_at, end, spans)
        ]
    return result
