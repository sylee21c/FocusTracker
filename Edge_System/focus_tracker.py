"""Study-session tracking independent of camera and Windows APIs."""
from dataclasses import dataclass
from contextlib import contextmanager
from datetime import datetime
import json
from pathlib import Path
import sqlite3
import uuid


@dataclass
class OpenInterval:
    event_id: str
    session_id: str
    kind: str
    app_name: str
    started_at: datetime

    def payload(self, end=None):
        return {'id': self.event_id, 'kind': self.kind, 'app_name': self.app_name,
                'started_at': self.started_at.isoformat(), 'ended_at': end.isoformat() if end else None}


class Outbox:
    """Ordered delivery survives a crash between upload and acknowledgement."""
    def __init__(self, directory):
        self.directory = Path(directory)
        self.directory.mkdir(parents=True, exist_ok=True)
        self.database = self.directory / 'queue.sqlite3'
        with self.connect() as db:
            db.executescript('''
                CREATE TABLE IF NOT EXISTS messages (
                    sequence INTEGER PRIMARY KEY AUTOINCREMENT,
                    session_id TEXT NOT NULL, payload TEXT NOT NULL, image TEXT,
                    blocked TEXT NOT NULL DEFAULT '');
                CREATE TABLE IF NOT EXISTS state (key TEXT PRIMARY KEY, value TEXT NOT NULL);
            ''')

    @contextmanager
    def connect(self):
        db = sqlite3.connect(self.database, timeout=10)
        try:
            with db:
                yield db
        finally:
            db.close()

    def append(self, interval, end=None, photo=None, state=None):
        image = ''
        if photo:
            path = self.directory / (interval.event_id + '.jpg')
            temporary = path.with_suffix('.tmp')
            temporary.write_bytes(photo)
            temporary.replace(path)
            image = str(path)
        payload = json.dumps(interval.payload(end))
        with self.connect() as db:
            db.execute('INSERT INTO messages(session_id,payload,image) VALUES (?,?,?)',
                       (interval.session_id, payload, image))
            if state is not None:
                db.execute('INSERT OR REPLACE INTO state(key,value) VALUES (?,?)', ('tracker', json.dumps(state)))

    def first(self):
        with self.connect() as db:
            return db.execute("SELECT sequence,session_id,payload,image FROM messages WHERE blocked='' ORDER BY sequence LIMIT 1").fetchone()

    def reject(self, sequence, reason):
        with self.connect() as db:
            db.execute('UPDATE messages SET blocked=? WHERE sequence=?', (reason, sequence))

    def retry_rejected(self):
        with self.connect() as db:
            db.execute("UPDATE messages SET blocked='' WHERE blocked!=''")

    def acknowledge(self, sequence):
        with self.connect() as db:
            row = db.execute('SELECT image FROM messages WHERE sequence=?', (sequence,)).fetchone()
            db.execute('DELETE FROM messages WHERE sequence=?', (sequence,))
        if row and row[0]:
            Path(row[0]).unlink(missing_ok=True)

    def count(self):
        with self.connect() as db:
            return db.execute('SELECT count(*) FROM messages').fetchone()[0]

    def save_state(self, value):
        with self.connect() as db:
            db.execute('INSERT OR REPLACE INTO state(key,value) VALUES (?,?)', ('tracker', json.dumps(value)))

    def load_state(self):
        with self.connect() as db:
            row = db.execute('SELECT value FROM state WHERE key=?', ('tracker',)).fetchone()
        return json.loads(row[0]) if row else None


class Tracker:
    def __init__(self, outbox, applications, absence_seconds=10):
        self.outbox = outbox
        self.default_applications = {name.lower() for name in applications}
        self.applications = self.default_applications
        self.absence_seconds = absence_seconds
        self.session = None
        self.missing_since = None
        self.open_intervals = {}
        self.last_sample = None
        self.last_identity = None
        self.recover()

    def recover(self):
        # A process that was stopped cannot observe the intervening time.
        state = self.outbox.load_state()
        if state and state.get('last_sample'):
            end = datetime.fromisoformat(state['last_sample'])
            for saved in list(state.get('open_intervals', [])):
                item = dict(saved)
                item['started_at'] = datetime.fromisoformat(item['started_at'])
                state['open_intervals'].remove(saved)
                self.outbox.append(OpenInterval(**item), max(end, item['started_at']), state=state)
        self.persist()

    def snapshot(self):
        return {
            'last_sample': self.last_sample.isoformat() if self.last_sample else None,
            'open_intervals': [dict(event_id=i.event_id, session_id=i.session_id, kind=i.kind,
                                    app_name=i.app_name, started_at=i.started_at.isoformat())
                               for i in self.open_intervals.values()]}

    def persist(self):
        self.outbox.save_state(self.snapshot())

    def close(self, kind, end):
        interval = self.open_intervals.pop(kind, None)
        if interval:
            self.outbox.append(interval, max(end, interval.started_at), state=self.snapshot())

    def suspend(self, when):
        for kind in list(self.open_intervals):
            self.close(kind, when)
        self.missing_since = None
        self.last_identity = None
        self.last_sample = when
        self.persist()

    def set_session(self, session, now):
        identity = (session['id'], session['revision']) if session else None
        if identity != self.last_identity:
            effective = datetime.fromisoformat(session['changed_at']) if session else now
            boundary = min(now, effective)
            if self.last_sample and (not session or (now - self.last_sample).total_seconds() > 3):
                boundary = min(boundary, self.last_sample)
            self.suspend(boundary)
            self.last_identity = identity
            configured = session.get('distraction_apps') if session else None
            self.applications = self.default_applications if configured is None else set(configured)
        self.session = session
        self.persist()

    def begin(self, kind, when, app_name='', photo=None):
        interval = OpenInterval(str(uuid.uuid4()), self.session['id'], kind, app_name, when)
        self.open_intervals[kind] = interval
        if self.last_sample is None or self.last_sample < when:
            self.last_sample = when
        self.outbox.append(interval, photo=photo, state=self.snapshot())

    def sample(self, when, present, application, photo=None):
        if not self.session or self.session['state'] != 'running':
            return
        if self.last_sample and (when - self.last_sample).total_seconds() > 3:
            self.suspend(self.last_sample)
        start = datetime.fromisoformat(self.session['changed_at'])
        if present is None:
            self.close('absence', self.last_sample or when)
            self.missing_since = None
        elif present:
            self.close('absence', when)
            self.missing_since = None
        else:
            self.missing_since = self.missing_since or max(when, start)
            if 'absence' not in self.open_intervals and (when - self.missing_since).total_seconds() >= self.absence_seconds:
                self.begin('absence', self.missing_since, photo=photo)
        application = (application or '').lower()
        active = self.open_intervals.get('application')
        if active and active.app_name != application:
            self.close('application', when)
        if application in self.applications and 'application' not in self.open_intervals:
            self.begin('application', max(when, start), app_name=application)
        self.last_sample = when
        self.persist()
