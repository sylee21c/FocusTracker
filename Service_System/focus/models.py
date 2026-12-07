import uuid

from django.conf import settings
from django.db import models
from django.core.files.storage import FileSystemStorage
from django.utils import timezone


class StudySession(models.Model):
    id = models.UUIDField(primary_key=True, default=uuid.uuid4, editable=False)
    owner = models.ForeignKey(settings.AUTH_USER_MODEL, on_delete=models.CASCADE)
    title = models.CharField(max_length=100, default='공부 세션')
    goal_minutes = models.PositiveSmallIntegerField(null=True, blank=True)
    distraction_apps = models.JSONField(null=True, blank=True)
    state = models.CharField(max_length=12, default='running')
    revision = models.PositiveIntegerField(default=1)
    started_at = models.DateTimeField(default=timezone.now)
    changed_at = models.DateTimeField(default=timezone.now)
    ended_at = models.DateTimeField(null=True, blank=True)

    class Meta:
        ordering = ['-started_at']
        constraints = [models.UniqueConstraint(
            fields=['owner'], condition=models.Q(state__in=['running', 'paused']),
            name='one_active_focus_session_per_owner')]


class SessionPause(models.Model):
    session = models.ForeignKey(StudySession, related_name='pauses', on_delete=models.CASCADE)
    started_at = models.DateTimeField()
    ended_at = models.DateTimeField(null=True)


class SessionCommand(models.Model):
    owner = models.ForeignKey(settings.AUTH_USER_MODEL, on_delete=models.CASCADE)
    command_id = models.UUIDField()
    fingerprint = models.CharField(max_length=64)
    session = models.ForeignKey(StudySession, on_delete=models.CASCADE)

    class Meta:
        constraints = [models.UniqueConstraint(fields=['owner', 'command_id'], name='unique_focus_command')]


def event_image(instance, filename):
    return f'focus/{instance.session_id}/{instance.id}.jpg'


def focus_photo_storage():
    return FileSystemStorage(location=settings.FOCUS_MEDIA_ROOT)


class BehaviorEvent(models.Model):
    id = models.UUIDField(primary_key=True)
    session = models.ForeignKey(StudySession, related_name='events', on_delete=models.CASCADE)
    kind = models.CharField(max_length=16, choices=[('absence', '자리 비움'), ('application', '지정 앱')])
    app_name = models.CharField(max_length=120, blank=True)
    started_at = models.DateTimeField()
    ended_at = models.DateTimeField(null=True, blank=True)
    image = models.ImageField(upload_to=event_image, storage=focus_photo_storage, blank=True)
    image_sha256 = models.CharField(max_length=64, blank=True)
    received_at = models.DateTimeField(default=timezone.now)

    @property
    def reference(self):
        return f'{settings.FOCUS_EVIDENCE_PREFIX}-{self.id.hex[:12].upper()}'


class EdgeDevice(models.Model):
    owner = models.OneToOneField(settings.AUTH_USER_MODEL, on_delete=models.CASCADE)
    device_id = models.CharField(max_length=64)
    last_seen = models.DateTimeField(default=timezone.now)
    camera_state = models.CharField(max_length=24, default='unknown')
    foreground_app = models.CharField(max_length=120, blank=True)
    queue_pending = models.PositiveIntegerField(default=0)


class FocusPreferences(models.Model):
    owner = models.OneToOneField(settings.AUTH_USER_MODEL, on_delete=models.CASCADE)
    distraction_apps = models.JSONField(default=list, blank=True)
