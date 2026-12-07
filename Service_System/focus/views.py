import hashlib
import json
import uuid
from datetime import datetime, time, timedelta

from django.db import IntegrityError, transaction
from django.db.models import Q
from django.shortcuts import get_object_or_404
from django.http import FileResponse, Http404, JsonResponse
from django.contrib.auth.decorators import login_required
from django.core.files.storage import default_storage
from django.shortcuts import render
from django.utils import timezone
from rest_framework.decorators import api_view, permission_classes
from rest_framework.permissions import IsAuthenticated
from rest_framework.permissions import AllowAny
from rest_framework.pagination import PageNumberPagination
from rest_framework.response import Response
from rest_framework.fields import IntegerField

from .models import BehaviorEvent, EdgeDevice, FocusPreferences, SessionCommand, SessionPause, StudySession
from .serializers import DistractionAppsInput, EventInput, EventSerializer, SessionSerializer
from .summary import summary


def session_data(session, request, *, timeline=False):
    return SessionSerializer(session, context={'request': request, 'timeline': timeline}).data


def owned_sessions(request):
    return StudySession.objects.filter(owner=request.user).prefetch_related('events', 'pauses')


def owned_events(request):
    return BehaviorEvent.objects.filter(session__owner=request.user).select_related('session')


def saved_distraction_apps(owner):
    return FocusPreferences.objects.filter(owner=owner).values_list('distraction_apps', flat=True).first()


@api_view(['GET', 'PUT'])
@permission_classes([IsAuthenticated])
def distraction_apps(request):
    if request.method == 'GET':
        return Response({'apps': saved_distraction_apps(request.user)})
    form = DistractionAppsInput(data=request.data)
    form.is_valid(raise_exception=True)
    apps = form.validated_data['apps']
    if apps is None:
        FocusPreferences.objects.filter(owner=request.user).delete()
    else:
        FocusPreferences.objects.update_or_create(owner=request.user, defaults={'distraction_apps': apps})
    return Response({'apps': apps})


@login_required
def web_records(request):
    records = owned_events(request).order_by('-started_at')[:100]
    return render(request, 'focus/records.html', {'records': records})


@login_required
def web_event(request, event_id):
    item = get_object_or_404(owned_events(request), pk=event_id)
    return render(request, 'focus/event.html', {'item': item})


@api_view(['GET'])
@permission_classes([IsAuthenticated])
def event_images(request):
    items = owned_events(request).filter(kind='absence').exclude(image='').order_by('-started_at', '-pk')
    paginator = PageNumberPagination()
    paginator.page_size = 20
    page = paginator.paginate_queryset(items, request)
    return paginator.get_paginated_response(EventSerializer(page, many=True, context={'request': request}).data)


@api_view(['GET'])
@permission_classes([IsAuthenticated])
def event_image(request, event_id):
    item = get_object_or_404(owned_events(request), pk=event_id)
    if not item.image:
        raise Http404
    try:
        stream = item.image.open('rb')
    except FileNotFoundError:
        # Older development records were created in MEDIA_ROOT.
        try:
            stream = default_storage.open(item.image.name, 'rb')
        except FileNotFoundError:
            raise Http404
    return FileResponse(stream, content_type='image/jpeg', headers={'Cache-Control': 'private, no-store'})


@api_view(['GET'])
@permission_classes([AllowAny])
def health(request):
    StudySession.objects.exists()
    return Response({'status': 'ok', 'service': 'FocusTracker', 'api_version': 1})


@api_view(['GET', 'POST'])
@permission_classes([IsAuthenticated])
def sessions(request):
    if request.method == 'GET':
        return Response([session_data(s, request) for s in owned_sessions(request)[:100]])
    return command(request, None, 'start')


@api_view(['GET'])
@permission_classes([IsAuthenticated])
def week(request):
    now = timezone.now()
    today = timezone.localdate(now)
    days = [today - timedelta(days=i) for i in range(6, -1, -1)]
    limits = [timezone.make_aware(datetime.combine(day, time.min)) for day in [*days, today + timedelta(days=1)]]
    rows = [{'date': day.isoformat(), 'focus_seconds': 0.0, 'sessions': []} for day in days]
    window = owned_sessions(request).filter(started_at__lt=limits[-1]).filter(
        Q(ended_at__isnull=True) | Q(ended_at__gt=limits[0]))
    for session in window:
        end = session.ended_at or now
        snapshot = summary(session, now=now, include_timeline=True)
        focused = [segment for segment in snapshot['timeline'] if segment['kind'] == 'focus']
        item = {'id': str(session.pk), 'title': session.title, 'state': session.state,
                'started_at': session.started_at}
        for row, left, right in zip(rows, limits, limits[1:]):
            if session.started_at >= right or end <= left:
                continue
            credited = sum(max(0, (min(right, segment['end']) - max(left, segment['start'])).total_seconds())
                           for segment in focused)
            row['focus_seconds'] += credited
            row['sessions'].append({**item, 'focus_seconds': round(credited, 1)})
    for row in rows:
        row['focus_seconds'] = round(row['focus_seconds'], 1)
    return Response({'days': rows})


@api_view(['GET'])
@permission_classes([IsAuthenticated])
def active(request):
    session = owned_sessions(request).filter(state__in=['running', 'paused']).first()
    if session is None:
        return JsonResponse(None, safe=False)
    return Response(session_data(session, request))


@api_view(['GET'])
@permission_classes([IsAuthenticated])
def detail(request, session_id):
    return Response(session_data(get_object_or_404(owned_sessions(request), pk=session_id), request, timeline=True))


@api_view(['POST'])
@permission_classes([IsAuthenticated])
def transition(request, session_id):
    action = request.data.get('action')
    if action not in ('pause', 'resume', 'stop'):
        return Response({'detail': 'pause, resume, stop 중 하나를 지정하세요.'}, status=400)
    return command(request, session_id, action)


def command(request, session_id, action):
    try:
        command_id = uuid.UUID(str(request.data.get('command_id', '')))
        revision = int(request.data.get('expected_revision', 0))
    except (ValueError, TypeError):
        return Response({'detail': 'command_id와 expected_revision을 확인하세요.'}, status=400)
    title = str(request.data.get('title', '공부 세션')).strip()
    if not title or len(title) > 100:
        return Response({'detail': '제목은 1~100자로 입력하세요.'}, status=400)
    goal = IntegerField(min_value=1, max_value=480, allow_null=True).run_validation(
        request.data.get('goal_minutes')) if action == 'start' else None
    command_values = [str(session_id), action, title, revision]
    if goal is not None:
        command_values.append(goal)
    fingerprint = hashlib.sha256(json.dumps(command_values).encode()).hexdigest()
    try:
        with transaction.atomic():
            old = SessionCommand.objects.filter(owner=request.user, command_id=command_id).first()
            if old:
                if old.fingerprint != fingerprint:
                    return Response({'detail': '다른 내용에 같은 명령 ID를 사용할 수 없습니다.'}, status=409)
                return Response(session_data(StudySession.objects.get(pk=old.session_id), request, timeline=True))
            now = timezone.now()
            if action == 'start':
                if StudySession.objects.filter(owner=request.user, state__in=['running', 'paused']).exists():
                    return Response({'detail': '진행 중인 세션을 먼저 종료하세요.'}, status=409)
                session = StudySession.objects.create(
                    owner=request.user, title=title, goal_minutes=goal, started_at=now, changed_at=now,
                    distraction_apps=saved_distraction_apps(request.user))
            else:
                session = get_object_or_404(StudySession.objects.select_for_update(), owner=request.user, pk=session_id)
                if session.revision != revision:
                    return Response({'detail': '세션 상태가 바뀌었습니다. 새로고침 후 다시 시도하세요.'}, status=409)
                if session.state == 'ended':
                    return Response({'detail': '이미 종료된 세션입니다.'}, status=409)
                if action == 'pause':
                    if session.state != 'running':
                        return Response({'detail': '이미 휴식 중입니다.'}, status=409)
                    SessionPause.objects.create(session=session, started_at=now)
                    session.state = 'paused'
                else:
                    if action == 'resume' and session.state != 'paused':
                        return Response({'detail': '이미 공부 중입니다.'}, status=409)
                    session.pauses.filter(ended_at=None).update(ended_at=now)
                    session.state = 'ended' if action == 'stop' else 'running'
                    if action == 'stop':
                        session.ended_at = now
                session.revision += 1
                session.changed_at = now
                session.save()
            SessionCommand.objects.create(owner=request.user, command_id=command_id,
                                          fingerprint=fingerprint, session=session)
    except IntegrityError:
        return Response({'detail': '동시에 상태가 변경되었습니다. 새로고침 후 다시 시도하세요.'}, status=409)
    return Response(session_data(session, request, timeline=True), status=201 if action == 'start' else 200)


@api_view(['POST'])
@permission_classes([IsAuthenticated])
def event(request, session_id):
    incoming = EventInput(data=request.data)
    incoming.is_valid(raise_exception=True)
    values = incoming.validated_data
    photo = values.pop('image', None)
    digest = ''
    if photo:
        digest = hashlib.sha256(photo.read()).hexdigest()
        photo.seek(0)
    with transaction.atomic():
        session = get_object_or_404(StudySession.objects.select_for_update(), pk=session_id, owner=request.user)
        if values['started_at'] < session.started_at:
            return Response({'detail': '세션 시작 전 기록입니다.'}, status=400)
        if session.ended_at and values['started_at'] >= session.ended_at:
            return Response({'detail': '세션 종료 후 기록입니다.'}, status=400)
        item = BehaviorEvent.objects.filter(pk=values['id']).first()
        if item:
            same = item.session_id == session.id and all(
                getattr(item, field) == values[field] for field in ('kind', 'app_name', 'started_at'))
            if not same or (photo and digest != item.image_sha256):
                return Response({'detail': '이벤트 ID가 다른 기록에 사용되었습니다.'}, status=409)
            end = values['ended_at']
            if item.ended_at and end and item.ended_at != end:
                return Response({'detail': '확정된 종료 시각을 변경할 수 없습니다.'}, status=409)
            if end and not item.ended_at:
                item.ended_at = end
                item.save(update_fields=['ended_at'])
            return Response(EventSerializer(item, context={'request': request}).data)
        item = BehaviorEvent.objects.create(session=session, image=photo or '', image_sha256=digest, **values)
    return Response(EventSerializer(item, context={'request': request}).data, status=201)


@api_view(['GET', 'POST'])
@permission_classes([IsAuthenticated])
def device(request):
    now = timezone.now()
    item = EdgeDevice.objects.filter(owner=request.user).first()
    if request.method == 'POST':
        device_id = str(request.data.get('device_id', ''))[:64]
        if not device_id:
            return Response({'detail': 'device_id가 필요합니다.'}, status=400)
        if item and item.device_id != device_id and now - item.last_seen < timedelta(seconds=15):
            return Response({'detail': '다른 PC가 기록 중입니다.'}, status=409)
        try:
            pending = max(0, int(request.data.get('queue_pending', 0)))
        except (ValueError, TypeError):
            return Response({'detail': 'queue_pending은 정수여야 합니다.'}, status=400)
        camera = str(request.data.get('camera_state', 'unknown'))
        if camera not in ('present', 'absent', 'unknown', 'error', 'idle'):
            return Response({'detail': '잘못된 camera_state입니다.'}, status=400)
        item, _ = EdgeDevice.objects.update_or_create(owner=request.user, defaults={
            'device_id': device_id, 'last_seen': now, 'camera_state': camera,
            'foreground_app': str(request.data.get('foreground_app', ''))[:120], 'queue_pending': pending})
    if not item:
        return Response({'online': False})
    return Response({'online': now - item.last_seen < timedelta(seconds=15), 'last_seen': item.last_seen,
                     'camera_state': item.camera_state, 'queue_pending': item.queue_pending,
                     'foreground_app': item.foreground_app})
