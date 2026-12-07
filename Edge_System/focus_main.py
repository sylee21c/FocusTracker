"""Live Windows/webcam collector. Start from scripts/start-focus.ps1."""
import argparse
from datetime import datetime, timezone
import hashlib
import json
import os
from pathlib import Path
import threading
import time
import uuid

os.environ.setdefault('YOLOv5_AUTOINSTALL', 'false')
os.environ.setdefault('OMP_NUM_THREADS', '4')

import cv2

from focus_camera import PersonDetector
from focus_client import FocusClient
from focus_tracker import Outbox, Tracker
from focus_windows import foreground_application

ROOT = Path(__file__).resolve().parent.parent


def parse_apps(value):
    names = list(dict.fromkeys(name.strip().lower() for name in value.split(',') if name.strip()))
    if not names or any(not name.endswith('.exe') or '/' in name or '\\' in name for name in names):
        raise ValueError('Use executable basenames, for example notepad.exe,game.exe')
    return names


class NetworkWorker:
    def __init__(self, server, token, outbox, device_id):
        self.server, self.token = server, token
        self.outbox, self.device_id = outbox, device_id
        self.stop = threading.Event()
        self.session = None
        self.updated = 0
        self.error = 'Waiting for server'
        self.camera = 'idle'
        self.app = ''
        self.threads = []
        for target in (self.poll, self.deliver):
            thread = threading.Thread(target=target, daemon=True)
            self.threads.append(thread)
            thread.start()

    def poll(self):
        client = FocusClient(self.server, self.token)
        while not self.stop.is_set():
            try:
                client.heartbeat(self.device_id, self.camera, self.app, self.outbox.count())
                session = client.get('/api/focus/active/')
                if session is None and self.session and self.session['state'] != 'ended':
                    previous = self.session['id']
                    session = client.get(f'/api/focus/sessions/{previous}/')
                self.session = session
                self.updated = time.monotonic()
                self.error = ''
            except Exception as error:
                self.error = str(error)
            self.stop.wait(1)

    def deliver(self):
        client = FocusClient(self.server, self.token)
        delay = 1
        while not self.stop.is_set():
            try:
                if client.deliver_one(self.outbox):
                    delay = 1
                    continue
                self.stop.wait(0.3)
            except Exception as error:
                print('FOCUS retry queued:', error, flush=True)
                self.stop.wait(delay)
                delay = min(delay * 2, 30)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--source', type=int, default=0)
    parser.add_argument('--server', default='http://127.0.0.1:8003')
    parser.add_argument('--apps')
    parser.add_argument('--configure-apps', action='store_true')
    parser.add_argument('--region', type=float, nargs=4, default=[0, 0, 1, 1])
    parser.add_argument('--calibrate', action='store_true')
    parser.add_argument('--seconds', type=float, default=0)
    parser.add_argument('--no-preview', action='store_true')
    parser.add_argument('--retry-rejected', action='store_true')
    args = parser.parse_args()
    if not (0 <= args.region[0] < args.region[2] <= 1 and 0 <= args.region[1] < args.region[3] <= 1):
        parser.error('Region must be normalized x1 y1 x2 y2')
    settings_file = ROOT / '.runtime/focus-apps.txt'
    saved = settings_file.read_text(encoding='utf-8').strip() if settings_file.exists() else 'notepad.exe'
    value = args.apps or saved
    if args.configure_apps and args.apps is None:
        value = input(f'Apps to track [{saved}]: ').strip() or saved
    try:
        apps = parse_apps(value)
    except ValueError as error:
        parser.error(str(error))
    if args.configure_apps:
        settings_file.parent.mkdir(exist_ok=True)
        settings_file.write_text(','.join(apps) + '\n', encoding='utf-8')
        print('Saved tracked apps: ' + ', '.join(apps))
        return
    credentials = ROOT / '.runtime/demo-credentials.json'
    private = json.loads(credentials.read_text(encoding='utf-8')) if credentials.exists() else {}
    token = os.getenv('FOCUS_TOKEN', '')
    if not token and args.server.rstrip('/') == 'http://127.0.0.1:8003':
        token = private.get('token', '')
    if not token:
        parser.error('Run setup-focus.ps1 or set FOCUS_TOKEN for this server')
    namespace = hashlib.sha256((args.server + token).encode()).hexdigest()[:20]
    outbox = Outbox(ROOT / '.runtime/focus' / namespace)
    if args.retry_rejected:
        outbox.retry_rejected()
    tracker = Tracker(outbox, apps)
    device_path = outbox.directory / 'device-id.txt'
    if not device_path.exists():
        device_path.write_text(str(uuid.uuid4()), encoding='utf-8')
    device_id = device_path.read_text(encoding='utf-8')
    camera = cv2.VideoCapture(args.source)
    if not camera.isOpened():
        if args.calibrate:
            camera.release()
            parser.error('Calibration requires a connected camera. Close other camera apps and check USB.')
        print('FOCUS camera unavailable; foreground app recording remains active', flush=True)
    detector = PersonDetector(Path(__file__).with_name('yolov5s.pt')) if camera.isOpened() else None
    network = NetworkWorker(args.server, token, outbox, device_id)
    region = args.region
    region_file = ROOT / '.runtime/focus-region.json'
    if region_file.exists() and region == [0, 0, 1, 1]:
        region = json.loads(region_file.read_text())
    started = time.monotonic()
    print('FOCUS server=' + args.server + ' apps=' + ','.join(apps), flush=True)
    try:
        previous_session_id = None
        while not args.seconds or time.monotonic() - started < args.seconds:
            now = datetime.now(timezone.utc)
            ok, frame = camera.read() if detector is not None else (False, None)
            fresh = time.monotonic() - network.updated <= 4
            tracker.set_session(network.session if fresh else None, now)
            session_id = tracker.session['id'] if tracker.session else None
            if session_id and session_id != previous_session_id:
                configured = ','.join(sorted(tracker.applications)) or '(none)'
                print(f'FOCUS session={session_id} tracked apps={configured}', flush=True)
            previous_session_id = session_id
            present = None
            photo = None
            if ok:
                if args.calibrate:
                    x, y, w, h = cv2.selectROI('Select study seat and press Enter', frame, False)
                    cv2.destroyWindow('Select study seat and press Enter')
                    if w and h:
                        height, width = frame.shape[:2]
                        region = [x / width, y / height, (x + w) / width, (y + h) / height]
                        region_file.write_text(json.dumps(region))
                    args.calibrate = False
                present, marked = detector.detect(frame, region)
                encoded_ok, encoded = cv2.imencode('.jpg', marked, [cv2.IMWRITE_JPEG_QUALITY, 88])
                if encoded_ok:
                    photo = encoded.tobytes()
                network.camera = 'unknown' if present is None else ('present' if present else 'absent')
            else:
                network.camera = 'error'
            current_app = foreground_application()
            network.app = current_app if current_app in tracker.applications else ''
            tracker.sample(now, present, current_app, photo)
            if ok and not args.no_preview:
                state = network.session['state'] if network.session and fresh else 'offline / no session'
                cv2.putText(marked, f'{state} | {network.camera} | queue {outbox.count()}', (10, 25),
                            cv2.FONT_HERSHEY_SIMPLEX, 0.5, (255, 180, 40), 2)
                cv2.imshow('FocusTracker - q to exit', marked)
                if cv2.waitKey(1) & 0xFF == ord('q'):
                    break
            time.sleep(0.2)
    except KeyboardInterrupt:
        pass
    finally:
        tracker.suspend(datetime.now(timezone.utc))
        camera.release()
        cv2.destroyAllWindows()
        deadline = time.monotonic() + 5
        while outbox.count() and time.monotonic() < deadline:
            time.sleep(0.1)
        network.stop.set()
        for thread in network.threads:
            thread.join(timeout=4)
        print('FOCUS remaining queued=' + str(outbox.count()), flush=True)


if __name__ == '__main__':
    main()
