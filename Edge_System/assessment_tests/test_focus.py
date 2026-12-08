from datetime import datetime, timedelta, timezone
import json
from pathlib import Path
import sys
from tempfile import TemporaryDirectory
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from focus_tracker import Outbox, Tracker


class FocusTrackerTests(unittest.TestCase):
    def setUp(self):
        self.temporary = TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.outbox = Outbox(self.temporary.name)
        self.tracker = Tracker(self.outbox, ['game.exe'])
        self.start = datetime.now(timezone.utc)
        self.session = {'id': 'session-a', 'revision': 1, 'state': 'running', 'changed_at': self.start.isoformat()}
        self.tracker.set_session(self.session, self.start)

    def sample(self, seconds, present, app=''):
        self.tracker.sample(self.start + timedelta(seconds=seconds), present, app, b'photo')

    def messages(self):
        with self.outbox.connect() as db:
            return [json.loads(row[0]) for row in db.execute('SELECT payload FROM messages ORDER BY sequence')]

    def test_short_absence_not_counted(self):
        for second in range(6): self.sample(second, False)
        self.sample(6, True)
        self.assertEqual(self.outbox.count(), 0)

    def test_confirmed_absence_has_one_snapshot_and_one_close(self):
        for second in range(16): self.sample(second, False)
        self.sample(16, True)
        messages = self.messages()
        self.assertEqual(len(messages), 2)
        self.assertEqual(messages[0]['id'], messages[1]['id'])
        self.assertIsNone(messages[0]['ended_at'])
        self.assertEqual(messages[1]['ended_at'], (self.start + timedelta(seconds=16)).isoformat())
        self.assertEqual(len(list(Path(self.temporary.name).glob('*.jpg'))), 1)

    def test_absence_threshold_requires_an_absent_sample_at_or_after_ten_seconds(self):
        for last_absent, observed_return, expected_records in (
            (8.25, 8.50, 0),
            (9.75, 9.90, 0),
            (9.90, 10.00, 0),
            (10.00, 10.25, 1),
            (11.25, 11.50, 1),
            (14.75, 15.00, 1),
        ):
            with self.subTest(last_absent=last_absent, observed_return=observed_return):
                outbox = Outbox(Path(self.temporary.name) / str(observed_return))
                tracker = Tracker(outbox, [])
                tracker.set_session(self.session, self.start)
                for tick in range(int(last_absent * 4) + 1):
                    tracker.sample(self.start + timedelta(seconds=tick / 4), False, '', b'photo')
                if last_absent % 0.25:
                    tracker.sample(self.start + timedelta(seconds=last_absent), False, '', b'photo')
                returned = self.start + timedelta(seconds=observed_return)
                tracker.sample(returned, True, '')
                with outbox.connect() as db:
                    messages = [json.loads(row[0]) for row in db.execute('SELECT payload FROM messages ORDER BY sequence')]
                self.assertEqual(len(messages), expected_records * 2)
                if expected_records:
                    opened, closed = messages
                    self.assertEqual(opened['id'], closed['id'])
                    self.assertEqual(opened['started_at'], self.start.isoformat())
                    self.assertEqual(closed['ended_at'], returned.isoformat())

    def test_camera_failure_does_not_count_as_absence(self):
        for second in range(20): self.sample(second, None)
        self.assertEqual(self.outbox.count(), 0)

    def test_foreground_app_change_closes_interval(self):
        self.sample(0, True, 'game.exe')
        self.sample(1, True, 'game.exe')
        self.sample(2, True, 'word.exe')
        self.assertEqual(len(self.messages()), 2)
        self.assertEqual(self.messages()[1]['ended_at'], (self.start + timedelta(seconds=2)).isoformat())

    def test_session_app_list_overrides_fallback_and_empty_list_disables_tracking(self):
        self.tracker.set_session({**self.session, 'id': 'custom', 'distraction_apps': ['notepad.exe']}, self.start)
        self.sample(0, True, 'game.exe')
        self.sample(1, True, 'NotePad.EXE')
        self.sample(2, True, '')
        self.assertEqual([entry['app_name'] for entry in self.messages()], ['notepad.exe', 'notepad.exe'])

        self.tracker.set_session({**self.session, 'id': 'disabled', 'distraction_apps': []}, self.start)
        self.sample(3, True, 'game.exe')
        self.sample(4, True, 'notepad.exe')
        self.assertEqual(self.outbox.count(), 2)

        self.tracker.set_session({**self.session, 'id': 'fallback', 'distraction_apps': None}, self.start)
        self.sample(5, True, 'game.exe')
        self.assertEqual(self.messages()[-1]['app_name'], 'game.exe')

    def test_pause_suppresses_both_streams(self):
        self.session.update(state='paused', revision=2)
        self.tracker.set_session(self.session, self.start)
        for second in range(20): self.sample(second, False, 'game.exe')
        self.assertEqual(self.outbox.count(), 0)

    def test_resume_restarts_absence_confirmation(self):
        for second in range(8): self.sample(second, False)
        paused = {**self.session, 'state': 'paused', 'revision': 2, 'changed_at': (self.start + timedelta(seconds=8)).isoformat()}
        self.tracker.set_session(paused, self.start + timedelta(seconds=8))
        self.sample(8, False)
        resumed = {**self.session, 'revision': 3, 'changed_at': (self.start + timedelta(seconds=9)).isoformat()}
        self.tracker.set_session(resumed, self.start + timedelta(seconds=9))
        for second in range(9, 18): self.sample(second, False)
        self.assertEqual(self.outbox.count(), 0)

    def test_process_recovery_ends_at_last_sample(self):
        self.sample(0, True, 'game.exe')
        self.sample(1, True, 'game.exe')
        Tracker(Outbox(self.temporary.name), ['game.exe'])
        messages = self.messages()
        self.assertEqual(messages[-1]['id'], messages[0]['id'])
        self.assertEqual(messages[-1]['ended_at'], (self.start + timedelta(seconds=1)).isoformat())

    def test_sampling_gap_is_not_recorded_as_observed_time(self):
        self.sample(0, True, 'game.exe')
        self.sample(1, True, 'game.exe')
        self.sample(20, True, '')
        self.assertEqual(self.messages()[-1]['ended_at'], (self.start + timedelta(seconds=1)).isoformat())

    def test_repolling_existing_session_after_a_gap_keeps_new_intervals_open(self):
        for seconds in range(12, 24):
            now = self.start + timedelta(seconds=seconds)
            self.tracker.set_session(self.session, now)
            self.sample(seconds, False, 'game.exe')
        self.tracker.set_session(self.session, self.start + timedelta(seconds=24))
        self.sample(24, True, '')

        events = self.messages()
        self.assertEqual(len(events), 4)
        for kind in ('application', 'absence'):
            opened, closed = (event for event in events if event['kind'] == kind)
            self.assertEqual(opened['id'], closed['id'])
            self.assertEqual(opened['started_at'], (self.start + timedelta(seconds=12)).isoformat())
            self.assertEqual(closed['ended_at'], (self.start + timedelta(seconds=24)).isoformat())

    def test_recovery_immediately_after_open_keeps_valid_end(self):
        self.sample(0, True, 'game.exe')
        Tracker(Outbox(self.temporary.name), ['game.exe'])
        messages = self.messages()
        self.assertEqual(len(messages), 2)
        self.assertEqual(messages[-1]['ended_at'], messages[-1]['started_at'])

    def test_rejected_message_is_retained_without_blocking_next(self):
        self.sample(0, True, 'game.exe')
        self.sample(1, True, '')
        first = self.outbox.first()[0]
        self.outbox.reject(first, 'HTTP 409')
        self.assertNotEqual(self.outbox.first()[0], first)
        self.assertEqual(self.outbox.count(), 2)
        self.outbox.retry_rejected()
        self.assertEqual(self.outbox.first()[0], first)

    def test_pause_and_stop_close_at_server_transition(self):
        for state, revision in [('paused', 2), ('ended', 4)]:
            offset = revision * 10
            self.tracker.set_session({**self.session, 'revision': revision - 1},
                                     self.start + timedelta(seconds=offset))
            self.sample(offset, True, 'game.exe')
            boundary = self.start + timedelta(seconds=offset + 1)
            self.tracker.set_session(
                {**self.session, 'state': state, 'revision': revision, 'changed_at': boundary.isoformat()},
                boundary + timedelta(seconds=1))
            self.sample(offset + 2, True, 'game.exe')
            self.assertEqual(self.messages()[-1]['ended_at'], boundary.isoformat())


if __name__ == '__main__':
    unittest.main()
