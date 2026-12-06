from contextlib import ExitStack
from datetime import datetime
import json
from pathlib import Path

import requests


class FocusClient:
    def __init__(self, server, token):
        self.server = server.rstrip('/')
        self.http = requests.Session()
        self.http.headers.update({'Authorization': 'Token ' + token, 'Accept': 'application/json'})

    def get(self, path):
        response = self.http.get(self.server + path, timeout=3, allow_redirects=False)
        response.raise_for_status()
        if response.status_code != 200:
            raise RuntimeError('Unexpected API response')
        return response.json()

    def heartbeat(self, device_id, camera_state, app, pending):
        response = self.http.post(self.server + '/api/focus/device/', json={
            'device_id': device_id, 'camera_state': camera_state,
            'foreground_app': app, 'queue_pending': pending}, timeout=3, allow_redirects=False)
        response.raise_for_status()

    def deliver_one(self, outbox):
        message = outbox.first()
        if not message:
            return False
        sequence, session_id, payload, image = message
        fields = json.loads(payload)
        with ExitStack() as stack:
            files = None
            if image:
                photo = stack.enter_context(Path(image).open('rb'))
                files = {'image': (Path(image).name, photo, 'image/jpeg')}
                data = {key: value for key, value in fields.items() if value is not None}
                response = self.http.post(self.server + f'/api/focus/sessions/{session_id}/events/',
                                          data=data, files=files, timeout=8, allow_redirects=False)
            else:
                response = self.http.post(self.server + f'/api/focus/sessions/{session_id}/events/',
                                          json=fields, timeout=8, allow_redirects=False)
        if response.status_code in (400, 404, 409, 410, 413, 415):
            outbox.reject(sequence, 'HTTP ' + str(response.status_code))
            print(f'FOCUS blocked sequence={sequence} HTTP={response.status_code}; retained for inspection', flush=True)
            return True
        response.raise_for_status()
        item = response.json()
        if response.status_code not in (200, 201) or item.get('id') != fields['id']:
            raise RuntimeError('Server did not acknowledge this event')
        outbox.acknowledge(sequence)
        state = 'closed' if item.get('ended_at') else 'open'
        print(f'{datetime.now():%Y-%m-%d %H:%M:%S} FOCUS {item.get("reference", fields["id"])} '
              f'{item["kind"]} {state} HTTP {response.status_code} {item.get("web_url", "")}', flush=True)
        return True
