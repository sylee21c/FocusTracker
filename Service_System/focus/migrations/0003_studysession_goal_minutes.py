from django.db import migrations, models


class Migration(migrations.Migration):
    dependencies = [('focus', '0002_alter_behaviorevent_image')]

    operations = [
        migrations.AddField(
            model_name='studysession',
            name='goal_minutes',
            field=models.PositiveSmallIntegerField(blank=True, null=True),
        ),
    ]
