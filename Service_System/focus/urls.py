from django.urls import path
from . import views

urlpatterns = [
    path('health/', views.health),
    path('sessions/', views.sessions),
    path('active/', views.active),
    path('device/', views.device),
    path('sessions/<uuid:session_id>/', views.detail),
    path('sessions/<uuid:session_id>/transition/', views.transition),
    path('sessions/<uuid:session_id>/events/', views.event),
]
