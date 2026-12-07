from django.conf import settings
from django.db import migrations, models


class Migration(migrations.Migration):
    dependencies = [
        migrations.swappable_dependency(settings.AUTH_USER_MODEL),
        ('focus', '0003_studysession_goal_minutes'),
    ]

    operations = [
        migrations.AddField(
            model_name='studysession',
            name='distraction_apps',
            field=models.JSONField(blank=True, null=True),
        ),
        migrations.CreateModel(
            name='FocusPreferences',
            fields=[
                ('id', models.BigAutoField(auto_created=True, primary_key=True, serialize=False, verbose_name='ID')),
                ('distraction_apps', models.JSONField(blank=True, default=list)),
                ('owner', models.OneToOneField(on_delete=models.CASCADE, to=settings.AUTH_USER_MODEL)),
            ],
        ),
    ]
