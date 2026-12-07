from django.urls import path
from . import views

urlpatterns = [
    path('event-images/', views.event_images, name='focus-event-images'),
    path('event-images/<uuid:event_id>/', views.event_image, name='focus-event-image'),
    path('health/', views.health),
    path('sessions/', views.sessions),
    path('week/', views.week),
    path('active/', views.active),
    path('device/', views.device),
    path('distraction-apps/', views.distraction_apps),
    path('sessions/<uuid:session_id>/', views.detail),
    path('sessions/<uuid:session_id>/transition/', views.transition),
    path('sessions/<uuid:session_id>/events/', views.event),
]
