import re

from rest_framework import serializers
from rest_framework.reverse import reverse

from .models import BehaviorEvent, StudySession
from .summary import summary


class EventSerializer(serializers.ModelSerializer):
    reference = serializers.ReadOnlyField()
    image = serializers.SerializerMethodField()
    web_url = serializers.SerializerMethodField()

    def get_image(self, item):
        if item.image:
            return reverse('focus-event-image', args=[item.pk], request=self.context.get('request'))
        return None

    def get_web_url(self, item):
        return reverse('focus-event-page', args=[item.pk], request=self.context.get('request'))

    class Meta:
        model = BehaviorEvent
        fields = ['id', 'reference', 'web_url', 'kind', 'app_name', 'started_at', 'ended_at', 'image', 'received_at']


class SessionSerializer(serializers.ModelSerializer):
    summary = serializers.SerializerMethodField()
    events = EventSerializer(many=True, read_only=True)

    class Meta:
        model = StudySession
        fields = ['id', 'title', 'goal_minutes', 'distraction_apps', 'state', 'revision', 'started_at',
                  'changed_at', 'ended_at', 'summary', 'events']

    def get_summary(self, obj):
        return summary(obj, include_timeline=self.context.get('timeline', False) and obj.state == 'ended')


class DistractionAppsInput(serializers.Serializer):
    apps = serializers.ListField(child=serializers.JSONField(), max_length=20, allow_null=True)

    def validate_apps(self, apps):
        if apps is None:
            return None
        names = []
        for value in apps:
            name = value.strip().lower() if isinstance(value, str) else ''
            if not (4 < len(name) <= 120 and name.endswith('.exe')) or re.search(r'[<>:"/\\|?*,\x00-\x1f]', name):
                raise serializers.ValidationError('경로 없이 notepad.exe처럼 실행 파일 이름만 입력하세요.')
            names.append(name)
        return list(dict.fromkeys(names))


class EventInput(serializers.Serializer):
    id = serializers.UUIDField()
    kind = serializers.ChoiceField(choices=['absence', 'application'])
    app_name = serializers.CharField(max_length=120, allow_blank=True, default='')
    started_at = serializers.DateTimeField()
    ended_at = serializers.DateTimeField(allow_null=True, required=False, default=None)
    image = serializers.ImageField(required=False, max_length=200)

    def validate(self, data):
        from datetime import timedelta
        from django.utils import timezone
        if data['ended_at'] and data['ended_at'] < data['started_at']:
            raise serializers.ValidationError('종료 시각은 시작 시각 이후여야 합니다.')
        if max(data['started_at'], data['ended_at'] or data['started_at']) > timezone.now() + timedelta(seconds=60):
            raise serializers.ValidationError('PC 시계를 확인하세요. 미래 시각은 기록할 수 없습니다.')
        if data['kind'] == 'application' and not data['app_name']:
            raise serializers.ValidationError('앱 이름이 필요합니다.')
        if data.get('image') and data['image'].size > 5 * 1024 * 1024:
            raise serializers.ValidationError('사진은 5MB 이하로 전송하세요.')
        return data
