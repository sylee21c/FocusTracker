from datetime import datetime, time, timedelta
import io
import json
from tempfile import TemporaryDirectory
from unittest.mock import patch
import uuid

from django.contrib.auth import get_user_model
from django.core.files.uploadedfile import SimpleUploadedFile
from django.test import override_settings
from django.utils import timezone
from PIL import Image
from rest_framework.test import APITestCase

from .models import BehaviorEvent, SessionPause, StudySession
from .summary import summary


class SessionApiTests(APITestCase):
    def setUp(self):
        self.user = get_user_model().objects.create_user(username='focus-user', password='private-test-password')
        self.other = get_user_model().objects.create_user(username='another-user', password='private-test-password')
        self.client.force_authenticate(self.user)
        self.media = TemporaryDirectory()
        self.override = override_settings(MEDIA_ROOT=self.media.name, FOCUS_MEDIA_ROOT=self.media.name)
        self.override.enable()
        self.addCleanup(self.override.disable)
        self.addCleanup(self.media.cleanup)

    def create(self):
        data = {'command_id': str(uuid.uuid4())}
        response = self.client.post('/api/focus/sessions/', data)
        self.assertEqual(response.status_code, 201)
        return response.json()

    def command(self, session, action, command_id=None):
        return self.client.post(f'/api/focus/sessions/{session["id"]}/transition/', {
            'command_id': command_id or str(uuid.uuid4()), 'expected_revision': session['revision'], 'action': action})

    def payload(self, **updates):
        payload = {'id': str(uuid.uuid4()), 'kind': 'absence', 'started_at': timezone.now().isoformat()}
        payload.update(updates)
        return payload

    def test_authentication_required(self):
        self.client.force_authenticate(None)
        self.assertIn(self.client.get('/api/focus/sessions/').status_code, (401, 403))

    def test_start_retry_and_conflicting_command_id(self):
        command = {'command_id': str(uuid.uuid4())}
        first = self.client.post('/api/focus/sessions/', command)
        again = self.client.post('/api/focus/sessions/', command)
        self.assertEqual(again.status_code, 200)
        self.assertEqual(first.json()['id'], again.json()['id'])
        self.assertEqual(StudySession.objects.count(), 1)
        self.assertEqual(self.client.post('/api/focus/sessions/', {**command, 'title': 'changed'}).status_code, 409)

    def test_only_one_active_session(self):
        self.create()
        self.assertEqual(self.client.post('/api/focus/sessions/', {'command_id': str(uuid.uuid4())}).status_code, 409)

    def test_distraction_apps_are_private_and_apply_to_the_next_session(self):
        path = '/api/focus/distraction-apps/'
        previous = self.create()
        self.assertIsNone(previous['distraction_apps'])
        saved = self.client.put(path, {'apps': [' NotePad.EXE ', 'notepad.exe', 'game.exe']}, format='json')
        self.assertEqual(saved.json(), {'apps': ['notepad.exe', 'game.exe']})
        self.assertIsNone(self.client.get('/api/focus/active/').json()['distraction_apps'])

        self.client.force_authenticate(self.other)
        self.assertEqual(self.client.get(path).json(), {'apps': None})
        self.client.force_authenticate(self.user)

        self.assertEqual(self.command(previous, 'stop').status_code, 200)
        current = self.create()
        self.assertEqual(current['distraction_apps'], ['notepad.exe', 'game.exe'])
        self.assertEqual(self.client.put(path, {'apps': []}, format='json').json(), {'apps': []})
        self.assertEqual(self.command(current, 'stop').status_code, 200)
        disabled = self.create()
        self.assertEqual(disabled['distraction_apps'], [])
        self.assertEqual(self.client.put(path, {'apps': None}, format='json').json(), {'apps': None})
        self.assertEqual(self.client.get('/api/focus/active/').json()['distraction_apps'], [])
        self.assertEqual(self.command(disabled, 'stop').status_code, 200)
        self.assertIsNone(self.create()['distraction_apps'])

    def test_distraction_apps_reject_invalid_values_without_overwriting(self):
        path = '/api/focus/distraction-apps/'
        self.assertEqual(self.client.put(path, {'apps': ['notepad.exe']}, format='json').status_code, 200)
        for apps in [['C:/Windows/notepad.exe'], ['C:\\notepad.exe'], ['notepad'], ['.exe'], [False], ['app.exe'] * 21]:
            with self.subTest(apps=apps):
                self.assertEqual(self.client.put(path, {'apps': apps}, format='json').status_code, 400)
        self.assertEqual(self.client.get(path).json(), {'apps': ['notepad.exe']})
        self.client.force_authenticate(None)
        self.assertIn(self.client.get(path).status_code, (401, 403))

    def test_goal_validates_persists_and_is_part_of_command_replay(self):
        command = {'command_id': str(uuid.uuid4()), 'goal_minutes': 50}
        self.assertEqual(self.client.post('/api/focus/sessions/', {**command, 'goal_minutes': 481}).status_code, 400)
        result = self.client.post('/api/focus/sessions/', command)
        self.assertEqual(result.status_code, 201)
        self.assertEqual(result.json()['goal_minutes'], 50)
        self.assertEqual(self.client.post('/api/focus/sessions/', command).status_code, 200)
        self.assertEqual(self.client.post('/api/focus/sessions/', {**command, 'goal_minutes': 25}).status_code, 409)
        self.assertEqual(self.client.get('/api/focus/active/').json()['goal_minutes'], 50)

    def test_pause_resume_stop_and_revision_conflict(self):
        session = self.create()
        pause = self.command(session, 'pause')
        self.assertEqual(pause.json()['state'], 'paused')
        self.assertEqual(self.command(session, 'stop').status_code, 409)
        resume = self.command(pause.json(), 'resume')
        self.assertEqual(resume.json()['state'], 'running')
        stop = self.command(resume.json(), 'stop')
        self.assertEqual(stop.json()['state'], 'ended')
        self.assertIsNone(self.client.get('/api/focus/active/').json())
        self.assertEqual(self.command(stop.json(), 'resume').status_code, 409)

    def test_transition_retry_does_not_pause_twice(self):
        session = self.create()
        command_id = str(uuid.uuid4())
        self.command(session, 'pause', command_id)
        response = self.command(session, 'pause', command_id)
        self.assertEqual(response.status_code, 200)
        self.assertEqual(SessionPause.objects.count(), 1)

    def test_other_account_cannot_read_or_change(self):
        session = self.create()
        self.client.force_authenticate(self.other)
        self.assertEqual(self.client.get(f'/api/focus/sessions/{session["id"]}/').status_code, 404)
        self.assertEqual(self.command(session, 'stop').status_code, 404)
        self.assertEqual(self.client.post(f'/api/focus/sessions/{session["id"]}/events/', self.payload()).status_code, 404)
        self.assertEqual(self.client.get('/api/focus/sessions/').json(), [])

    def test_event_open_close_replay_and_conflicts(self):
        session = self.create()
        path = f'/api/focus/sessions/{session["id"]}/events/'
        payload = self.payload()
        self.assertEqual(self.client.post(path, payload).status_code, 201)
        self.assertEqual(self.client.get('/api/focus/active/').json()['summary']['focus_status'], 'absence')
        self.assertEqual(self.client.post(path, payload).status_code, 200)
        closed = {**payload, 'ended_at': timezone.now().isoformat()}
        self.assertEqual(self.client.post(path, closed).status_code, 200)
        self.assertEqual(self.client.get('/api/focus/active/').json()['summary']['focus_status'], 'focused')
        self.assertEqual(self.client.post(path, closed).status_code, 200)
        self.assertEqual(self.client.post(path, {**closed, 'ended_at': (timezone.now() + timedelta(seconds=1)).isoformat()}).status_code, 409)
        self.assertEqual(self.client.post(path, {**payload, 'kind': 'application', 'app_name': 'game.exe'}).status_code, 409)
        self.assertEqual(BehaviorEvent.objects.count(), 1)

    def test_events_before_start_or_in_future_rejected(self):
        session = self.create()
        path = f'/api/focus/sessions/{session["id"]}/events/'
        self.assertEqual(self.client.post(path, self.payload(started_at=(timezone.now() - timedelta(days=1)).isoformat())).status_code, 400)
        self.assertEqual(self.client.post(path, self.payload(started_at=(timezone.now() + timedelta(hours=1)).isoformat())).status_code, 400)

    def test_invalid_event_shape_rejected(self):
        session = self.create()
        path = f'/api/focus/sessions/{session["id"]}/events/'
        self.assertEqual(self.client.post(path, self.payload(kind='application')).status_code, 400)
        self.assertEqual(self.client.post(path, self.payload(ended_at=(timezone.now() - timedelta(days=1)).isoformat())).status_code, 400)

    def test_snapshot_multipart_and_hash_replay(self):
        session = self.create()
        path = f'/api/focus/sessions/{session["id"]}/events/'
        output = io.BytesIO()
        Image.new('RGB', (20, 20), 'white').save(output, 'JPEG')
        payload = self.payload()
        for status in (201, 200):
            photo = SimpleUploadedFile('seat.jpg', output.getvalue(), content_type='image/jpeg')
            response = self.client.post(path, {**payload, 'image': photo}, format='multipart')
            self.assertEqual(response.status_code, status)
            self.assertIn('/api/focus/event-images/', response.json()['image'])
        item = response.json()
        self.assertTrue(item['reference'].startswith('5625-'))
        self.assertEqual(b''.join(self.client.get(item['image']).streaming_content), output.getvalue())
        self.client.force_login(self.user)
        self.assertContains(self.client.get(item['web_url']), item['reference'])
        self.assertContains(self.client.get('/focus/'), item['reference'])
        gallery = self.client.get('/api/focus/event-images/').json()
        self.assertEqual(gallery['count'], 1)
        self.assertEqual(gallery['results'][0]['reference'], item['reference'])
        self.client.force_authenticate(self.other)
        self.client.force_login(self.other)
        self.assertEqual(self.client.get('/api/focus/event-images/').json()['results'], [])
        self.assertEqual(self.client.get(item['image']).status_code, 404)
        self.assertEqual(self.client.get(item['web_url']).status_code, 404)
        self.assertEqual(BehaviorEvent.objects.count(), 1)

    def test_device_lease_and_account_isolation(self):
        payload = {'device_id': 'pc-a', 'camera_state': 'present', 'queue_pending': 0}
        self.assertEqual(self.client.post('/api/focus/device/', payload).status_code, 200)
        self.assertTrue(self.client.get('/api/focus/device/').json()['online'])
        self.assertEqual(self.client.post('/api/focus/device/', {**payload, 'device_id': 'pc-b'}).status_code, 409)
        self.client.force_authenticate(self.other)
        self.assertFalse(self.client.get('/api/focus/device/').json()['online'])

    def test_summary_clips_pauses_session_end_and_same_kind_overlap(self):
        start = timezone.now() - timedelta(minutes=10)
        session = StudySession.objects.create(owner=self.user, state='ended', started_at=start,
                                              ended_at=start + timedelta(seconds=100))
        SessionPause.objects.create(session=session, started_at=start + timedelta(seconds=20), ended_at=start + timedelta(seconds=40))
        for left, right in [(10, 60), (50, 150)]:
            BehaviorEvent.objects.create(id=uuid.uuid4(), session=session, kind='absence',
                                        started_at=start + timedelta(seconds=left), ended_at=start + timedelta(seconds=right))
        BehaviorEvent.objects.create(id=uuid.uuid4(), session=session, kind='application', app_name='game.exe',
                                    started_at=start + timedelta(seconds=30), ended_at=start + timedelta(seconds=50))
        result = summary(session)
        self.assertEqual(result['elapsed_seconds'], 100)
        self.assertEqual(result['pause_seconds'], 20)
        self.assertEqual(result['absence']['seconds'], 70)
        self.assertEqual(result['application']['seconds'], 10)
        self.assertEqual(result['focus_seconds'], 10)
        self.assertEqual(result['focus_status'], 'ended')

    def test_focus_freezes_for_distractions_and_resumes_after_they_close(self):
        start = timezone.now() - timedelta(minutes=1)
        session = StudySession.objects.create(owner=self.user, started_at=start)
        app = BehaviorEvent.objects.create(id=uuid.uuid4(), session=session, kind='application',
                                           app_name='game.exe', started_at=start + timedelta(seconds=5))
        app_only = summary(session, now=start + timedelta(seconds=9))
        self.assertEqual((app_only['focus_status'], app_only['focus_app'], app_only['focus_seconds']),
                         ('application', 'game.exe', 5))
        away = BehaviorEvent.objects.create(id=uuid.uuid4(), session=session, kind='absence',
                                            started_at=start + timedelta(seconds=10))
        snapshot = summary(session, now=start + timedelta(seconds=22))
        self.assertEqual((snapshot['focus_status'], snapshot['focus_seconds']), ('absence', 5))
        app.ended_at = start + timedelta(seconds=15)
        away.ended_at = start + timedelta(seconds=22)
        app.save(update_fields=['ended_at'])
        away.save(update_fields=['ended_at'])
        recovered = summary(session, now=start + timedelta(seconds=26))
        self.assertEqual((recovered['focus_status'], recovered['focus_seconds']), ('focused', 9))

    def test_manual_pause_ends_stale_open_distraction_at_its_boundary(self):
        start = timezone.now() - timedelta(minutes=1)
        session = StudySession.objects.create(owner=self.user, started_at=start, state='paused')
        SessionPause.objects.create(session=session, started_at=start + timedelta(seconds=20))
        BehaviorEvent.objects.create(id=uuid.uuid4(), session=session, kind='absence',
                                     started_at=start + timedelta(seconds=10))
        paused = summary(session, now=start + timedelta(seconds=25))
        self.assertEqual((paused['focus_status'], paused['focus_seconds']), ('paused', 10))
        session.pauses.update(ended_at=start + timedelta(seconds=30))
        session.state = 'running'
        resumed = summary(session, now=start + timedelta(seconds=35))
        self.assertEqual((resumed['focus_status'], resumed['focus_seconds']), ('focused', 15))

    def test_open_event_stops_growing_at_session_end(self):
        start = timezone.now() - timedelta(seconds=100)
        session = StudySession.objects.create(owner=self.user, started_at=start, state='ended', ended_at=start + timedelta(seconds=30))
        BehaviorEvent.objects.create(id=uuid.uuid4(), session=session, kind='absence', started_at=start + timedelta(seconds=10))
        self.assertEqual(summary(session)['absence']['seconds'], 20)

    def test_completed_timeline_is_ordered_with_clickable_event_ids(self):
        start = timezone.now() - timedelta(minutes=1)
        session = StudySession.objects.create(owner=self.user, state='ended', started_at=start,
                                              ended_at=start + timedelta(seconds=40))
        def at(seconds):
            return start + timedelta(seconds=seconds)

        SessionPause.objects.create(session=session, started_at=at(20), ended_at=at(30))
        app = BehaviorEvent.objects.create(id=uuid.uuid4(), session=session, kind='application', app_name='game.exe',
                                           started_at=at(5), ended_at=at(25))
        away = BehaviorEvent.objects.create(id=uuid.uuid4(), session=session, kind='absence',
                                            started_at=at(10), ended_at=at(35))
        rows = summary(session, include_timeline=True)['timeline']
        self.assertEqual([(r['kind'], r['event_id'], (r['end'] - r['start']).total_seconds()) for r in rows],
                         [('focus', None, 5), ('application', str(app.id), 5),
                          ('absence', str(away.id), 10), ('pause', None, 10),
                          ('absence', str(away.id), 5), ('focus', None, 5)])
        detail = self.client.get(f'/api/focus/sessions/{session.id}/').json()
        self.assertEqual(detail['summary']['timeline'][2]['event_id'], str(away.id))

    def test_week_splits_focus_across_local_midnight_and_is_account_scoped(self):
        midnight = timezone.make_aware(datetime.combine(timezone.localdate(), time.min))
        session = StudySession.objects.create(owner=self.user, state='ended', started_at=midnight - timedelta(seconds=60),
                                              ended_at=midnight + timedelta(seconds=60))
        SessionPause.objects.create(session=session, started_at=midnight - timedelta(seconds=10),
                                    ended_at=midnight + timedelta(seconds=20))
        StudySession.objects.create(owner=self.other, state='ended', started_at=midnight,
                                    ended_at=midnight + timedelta(seconds=500))
        with patch('focus.views.timezone.now', return_value=midnight + timedelta(hours=1)):
            rows = self.client.get('/api/focus/week/').json()['days']
        self.assertEqual(len(rows), 7)
        self.assertEqual([row['focus_seconds'] for row in rows], [0, 0, 0, 0, 0, 50, 40])
        self.assertEqual([row['sessions'][0]['id'] for row in rows[-2:]], [str(session.id)] * 2)
        self.assertTrue(all(len(row['sessions']) == 1 for row in rows[-2:]))

    def test_late_retry_of_pre_stop_event_accepted(self):
        session = self.create()
        payload = self.payload()
        ended = self.command(session, 'stop')
        self.assertEqual(ended.status_code, 200)
        response = self.client.post(f'/api/focus/sessions/{session["id"]}/events/', payload)
        self.assertEqual(response.status_code, 201)
