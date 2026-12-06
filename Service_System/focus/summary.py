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


def summary(session, now=None):
    end = session.ended_at or now or timezone.now()
    pauses = union_intervals([
        (max(p.started_at, session.started_at), min(p.ended_at or end, end))
        for p in session.pauses.all()])
    totals = {}
    open_events = {}
    excluded = list(pauses)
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
    return {
        'elapsed_seconds': round(elapsed, 1),
        'pause_seconds': round(seconds(pauses), 1),
        'focus_seconds': round(max(0, elapsed - seconds(excluded)), 1),
        'focus_status': focus_status,
        'focus_app': open_events['application'].app_name if focus_status == 'application' else '',
        **totals,
    }
