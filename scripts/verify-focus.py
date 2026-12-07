"""Replay a controlled input trace through the real HTTP server and durable queue."""
from datetime import datetime, timedelta, timezone
import io
import json
import os
from pathlib import Path
import secrets
import socket
import subprocess
import sys
from tempfile import TemporaryDirectory
import time
import uuid

from PIL import Image
import requests

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / 'Edge_System'))
from focus_client import FocusClient
from focus_tracker import Outbox, Tracker


def main():
    with TemporaryDirectory(prefix='focus-http-') as temporary:
        directory = Path(temporary)
        env = dict(os.environ, DJANGO_DB_PATH=str(directory / 'test.sqlite3'),
                   DJANGO_MEDIA_ROOT=str(directory / 'media'), FOCUS_MEDIA_ROOT=str(directory / 'focus-media'), PYTHONUTF8='1')
        python = os.environ.get('FOCUS_SERVER_PYTHON', ROOT / '.venv/Scripts/python.exe')
        manage = ROOT / 'Service_System/manage.py'
        token = secrets.token_hex(20)
        password = secrets.token_urlsafe(20)
        env['FOCUS_HTTP_TEST_TOKEN'] = token
        env['FOCUS_HTTP_TEST_PASSWORD'] = password
        subprocess.run([str(python), str(manage), 'migrate', '--noinput'], env=env, check=True, stdout=subprocess.DEVNULL)
        seed = ('import os; from django.contrib.auth import get_user_model; '
                'from rest_framework.authtoken.models import Token; '
                'u=get_user_model().objects.create_user(username="integration",'
                'password=os.environ["FOCUS_HTTP_TEST_PASSWORD"]); '
                'Token.objects.create(user=u,key=os.environ["FOCUS_HTTP_TEST_TOKEN"])')
        subprocess.run([str(python), str(manage), 'shell', '-c', seed], env=env, check=True, stdout=subprocess.DEVNULL)
        with socket.socket() as probe:
            probe.bind(('127.0.0.1', 0))
            port = probe.getsockname()[1]
        origin = f'http://127.0.0.1:{port}'
        process = subprocess.Popen([str(python), str(manage), 'runserver', f'127.0.0.1:{port}', '--noreload'],
                                   env=env, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        try:
            for attempt in range(100):
                try:
                    if requests.get(origin + '/api/health/', timeout=0.5).status_code == 200:
                        break
                except requests.RequestException:
                    time.sleep(0.1)
            else:
                raise RuntimeError('Isolated server failed to start')
            http = requests.Session()
            http.headers['Authorization'] = 'Token ' + token

            def post(path, fields):
                result = http.post(origin + path, json=fields, timeout=5)
                result.raise_for_status()
                return result

            session = post('/api/focus/sessions/', {'command_id': str(uuid.uuid4())}).json()
            sid = session['id']
            # Backdate only this disposable test session so the trace is historical.
            adjust = ('from focus.models import StudySession; from django.utils import timezone; '
                      'from datetime import timedelta; t=timezone.now()-timedelta(seconds=40); '
                      f'StudySession.objects.filter(pk="{sid}").update(started_at=t,changed_at=t)')
            subprocess.run([str(python), str(manage), 'shell', '-c', adjust], env=env, check=True, stdout=subprocess.DEVNULL)
            session = http.get(origin + '/api/focus/active/', timeout=5).json()
            start = datetime.fromisoformat(session['started_at']) + timedelta(seconds=1)
            outbox = Outbox(directory / 'queue')
            tracker = Tracker(outbox, ['game.exe'])
            tracker.set_session(session, start)
            photo = io.BytesIO()
            Image.new('RGB', (48, 32), 'white').save(photo, 'JPEG')
            for second in range(7):
                tracker.sample(start + timedelta(seconds=second), second == 6, '', photo.getvalue())
            assert outbox.count() == 0, 'Five-second absence should not create an event'
            for second in range(7, 25):
                tracker.sample(start + timedelta(seconds=second), second == 24,
                               'game.exe' if 10 <= second < 14 else '', photo.getvalue())
            trace_messages = []
            with outbox.connect() as db:
                trace_messages = [json.loads(row[0]) for row in db.execute('SELECT payload FROM messages ORDER BY sequence')]
            assert len(trace_messages) == 4
            reopened = Outbox(directory / 'queue')
            client = FocusClient(origin, token)
            while client.deliver_one(reopened):
                pass
            data = client.get(f'/api/focus/sessions/{sid}/')
            assert data['summary']['absence'] == {'seconds': 17.0, 'count': 1}
            assert data['summary']['application'] == {'seconds': 4.0, 'count': 1}
            assert data['summary']['focus_status'] == 'focused'
            assert abs((data['summary']['elapsed_seconds'] - data['summary']['focus_seconds']) - 17) < 0.11
            absence = next(item for item in data['events'] if item['kind'] == 'absence')
            image = absence['image']
            assert absence['reference'].startswith('5625-')
            gallery = client.get('/api/focus/event-images/')
            assert gallery['count'] == 1 and gallery['results'][0]['reference'] == absence['reference']
            assert http.get(image, timeout=5).content == photo.getvalue()
            assert requests.get(image, timeout=5).status_code in (401, 403)
            assert requests.get(absence['web_url'], timeout=5, allow_redirects=False).status_code == 302
            with requests.Session() as web:
                login_url = origin + '/accounts/login/'
                web.get(login_url, timeout=5).raise_for_status()
                web.post(login_url, data={'username': 'integration', 'password': password,
                         'csrfmiddlewaretoken': web.cookies['csrftoken']}, timeout=5).raise_for_status()
                page = web.get(absence['web_url'], timeout=5)
                page.raise_for_status()
                assert absence['reference'] in page.text
                assert web.get(image, timeout=5).content == photo.getvalue()
            replay = post(f'/api/focus/sessions/{sid}/events/', trace_messages[0])
            assert replay.status_code == 200
            assert len(client.get(f'/api/focus/sessions/{sid}/')['events']) == 2
            changed = dict(trace_messages[0], app_name='changed.exe')
            assert http.post(origin + f'/api/focus/sessions/{sid}/events/', json=changed, timeout=5).status_code == 409
            paused = post(f'/api/focus/sessions/{sid}/transition/', {
                'command_id': str(uuid.uuid4()), 'action': 'pause', 'expected_revision': session['revision']}).json()
            tracker.set_session(paused, datetime.now(timezone.utc))
            for second in range(16):
                tracker.sample(datetime.now(timezone.utc) + timedelta(seconds=second), False, 'game.exe')
            assert outbox.count() == 0
            ended = post(f'/api/focus/sessions/{sid}/transition/', {
                'command_id': str(uuid.uuid4()), 'action': 'stop', 'expected_revision': paused['revision']}).json()
            assert ended['state'] == 'ended'
            assert client.get('/api/focus/active/') is None
            apps_path = '/api/focus/distraction-apps/'
            response = http.put(origin + apps_path, json={'apps': ['Notepad.exe']}, timeout=5)
            response.raise_for_status()
            assert response.json() == {'apps': ['notepad.exe']}
            configured = post('/api/focus/sessions/', {'command_id': str(uuid.uuid4())}).json()
            assert configured['distraction_apps'] == ['notepad.exe']
            response = http.put(origin + apps_path, json={'apps': []}, timeout=5)
            response.raise_for_status()
            tracker.set_session(client.get('/api/focus/active/'), datetime.now(timezone.utc))
            assert tracker.applications == {'notepad.exe'}
            tracker.sample(datetime.now(timezone.utc), True, 'game.exe')
            assert outbox.count() == 0
            tracker.sample(datetime.now(timezone.utc), True, 'notepad.exe')
            tracker.sample(datetime.now(timezone.utc), True, '')
            while client.deliver_one(reopened):
                pass
            configured_id = configured['id']
            recorded = client.get(f'/api/focus/sessions/{configured_id}/')['events']
            assert [item['app_name'] for item in recorded] == ['notepad.exe']
            post(f'/api/focus/sessions/{configured_id}/transition/', {
                'command_id': str(uuid.uuid4()), 'action': 'stop', 'expected_revision': configured['revision']})
            disabled = post('/api/focus/sessions/', {'command_id': str(uuid.uuid4())}).json()
            assert disabled['distraction_apps'] == []
            tracker.set_session(client.get('/api/focus/active/'), datetime.now(timezone.utc))
            tracker.sample(datetime.now(timezone.utc), True, 'notepad.exe')
            assert outbox.count() == 0
            result = {
                'passed': True, 'transport': 'real local HTTP', 'input': 'controlled timestamp and detection trace',
                'actual_webcam_used': False, 'short_absence_events': 0,
                'absence_seconds': 17, 'application_seconds': 4, 'event_count_after_replay': 2,
                'focus_excluded_seconds': 17, 'focus_resumed_after_events': True,
                'changed_event_http_status': 409, 'pause_added_events': 0,
                'snapshot_http_and_bytes_verified': True, 'reopened_queue_empty': outbox.count() == 0,
                'shared_reference': absence['reference'], 'anonymous_photo_blocked': True,
                'gallery_lists_same_record': True,
                'web_detail_and_authenticated_photo_verified': True,
                'distraction_apps': {
                    'applies_on_next_session': True,
                    'tracked_executable': recorded[0]['app_name'],
                    'events_after_disabling': outbox.count(),
                },
            }
            evidence = ROOT / 'evidence'
            evidence.mkdir(exist_ok=True)
            (evidence / 'focus-http.json').write_text(json.dumps(result, indent=2), encoding='utf-8')
            print(json.dumps(result, indent=2))
        finally:
            process.terminate()
            process.wait(timeout=10)


if __name__ == '__main__':
    main()
