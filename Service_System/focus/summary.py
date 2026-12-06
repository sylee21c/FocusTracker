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
    for kind in ('absence', 'application'):
        intervals = []
        count = 0
        for event in session.events.all():
            if event.kind != kind:
                continue
            start = max(event.started_at, session.started_at)
            stop = min(event.ended_at or end, end)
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
    return {
        'elapsed_seconds': round(max(0, (end - session.started_at).total_seconds()), 1),
        'pause_seconds': round(seconds(pauses), 1),
        **totals,
    }
