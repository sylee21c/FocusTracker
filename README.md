# FocusTracker

공부 세션 중 자리 비움과 지정 앱 사용 시간을 기록하는 기말 프로젝트입니다. YOLOv5 웹캠 검출, Django REST API, Windows 전면 앱 조회와 Android 앱을 연결합니다.

## 실행

처음 한 번 PowerShell에서 서버와 로컬 계정을 준비합니다.

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\setup-focus.ps1
```

서버를 실행합니다.

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\start-focus-server.ps1
```

서버 확인 주소는 http://127.0.0.1:8003/api/focus/health/ 입니다. 로컬 계정 정보는 `.runtime/demo-credentials.json`에 있습니다.

Android 앱은 `artifacts/FocusTracker-debug.apk`를 설치합니다. 에뮬레이터 서버 주소는 `http://10.0.2.2:8003`입니다. 실제 휴대폰은 같은 Wi-Fi에 연결하고 PC의 LAN 주소와 8003 포트를 입력합니다. 설정에서 같은 서버의 계정으로 로그인합니다.

PC 기록기는 별도 PowerShell에서 실행합니다. 웹캠을 책상 앞 의자와 상체가 보이도록 맞춥니다. 처음에는 `-Calibrate`로 공부 자리 영역을 드래그하고 Enter를 누릅니다. 설정은 다음 실행에도 유지됩니다.

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\start-focus.ps1 -Calibrate -Apps "notepad.exe"
```

`notepad.exe`는 집계 여부를 확인할 테스트 앱입니다. 실제 사용할 때는 `-Apps "게임실행파일.exe,다른앱.exe"`처럼 지정합니다. 웹캠 영상 위에 영역과 사람 검출 상자, 현재 세션 상태가 나타납니다. q 또는 Ctrl+C로 종료합니다.

`powershell -ExecutionPolicy Bypass -File .\scripts\start-focus.ps1 -ConfigureApps`로 실행파일 이름을 입력하고 저장할 수 있습니다. 이후에는 `-Apps` 없이 실행해도 저장된 목록을 사용합니다.

다른 PC에 설치할 때는 Python 3.12로 `scripts/setup-edge.ps1`을 실행해 CPU용 PyTorch와 YOLOv5 환경을 준비합니다. 현재 작업 PC의 `.venv-edge`는 기존 공통평가에 설치한 Python 3.12 패키지를 재사용합니다.

## 사용 흐름

1. 서버와 PC 기록기를 실행하고 Android 앱에서 공부 시작을 누릅니다.
2. 책상 영역에서 사람이 10초 연속 사라지면 이탈이 시작된 시각과 빈자리 사진을 저장합니다. 사람이 돌아오면 구간을 닫습니다.
3. 지정 앱이 전면 창에 열린 동안 앱 사용 구간을 기록합니다.
4. 휴식을 누르면 집계를 멈추고, 계속하기를 누르면 다시 시작합니다.
5. 종료 후 유형별 합계와 타임라인을 확인합니다. `자리 비움 사진`을 누르면 본인 계정의 사진을 최근 순서로 20장씩 볼 수 있습니다. 기록 번호를 누르면 해당 사진이 열립니다.

PC가 기록을 전송하면 터미널에 `5625-...`로 시작하는 기록 번호와 웹 상세 주소가 표시됩니다. 같은 서버 계정으로 로그인한 뒤 `/focus/`에서 웹 기록을 열고 Android 타임라인에서 같은 번호를 확인합니다. 기말 식별번호 접두사는 서버의 `FOCUS_EVIDENCE_PREFIX` 환경변수로 설정할 수 있습니다.

자리 비움과 지정 앱 시간은 각각 계산합니다. 동일 유형에서 겹치는 구간은 한 번만 합산하고, 휴식 시간과 세션 밖의 시간은 제외합니다. 카메라 오류나 검은 화면은 확인 불가 상태로 처리합니다. 앱 사용 기록에는 지정한 실행파일 이름과 시각을 저장합니다.

서버와 PC의 시계를 자동 동기화하고 사용합니다. 서버 연결이 끊기면 PC가 새 구간 기록을 멈추고, 저장된 전송 대기열은 연결이 복구되면 같은 이벤트 ID로 재전송합니다. 영구 오류로 거절된 구간은 대기열에 보관하며 나머지 구간을 계속 전송합니다. 원인을 고친 후 `focus_main.py --retry-rejected`로 다시 전송할 수 있습니다.

## 검증

```powershell
.\.venv\Scripts\python.exe .\Service_System\manage.py test focus blog --noinput
.\.venv\Scripts\python.exe -m unittest discover -s Edge_System/assessment_tests -p test_focus.py -v
.\.venv-edge\Scripts\python.exe .\scripts\verify-focus.py
```

`verify-focus.py`는 임시 DB와 실제 로컬 HTTP 서버에서 시간과 검출 입력을 재생합니다. 기존 작업 DB와 사진은 그대로 유지합니다. 검증 범위와 결과는 `evidence`에 있습니다.

Android 빌드는 `scripts/build-android.ps1`, 서버 ZIP은 `scripts/package_server.py`로 생성합니다. 클라우드 절차는 [PythonAnywhere 설정](docs/PYTHONANYWHERE.md)에 있습니다.

## 환경변수

| 시스템 | 환경변수 |
| --- | --- |
| Django 배포 | `DJANGO_SECRET_KEY`, `DJANGO_DEBUG`, `DJANGO_ALLOWED_HOSTS`, `DJANGO_CSRF_TRUSTED_ORIGINS` |
| Django 저장 경로 | `DJANGO_DB_PATH`, `DJANGO_MEDIA_ROOT`, `FOCUS_MEDIA_ROOT` |
| 기록 번호 | `FOCUS_EVIDENCE_PREFIX` |
| Windows 기록기 | `FOCUS_TOKEN` |
| Android 빌드 | `ANDROID_HOME`, `JAVA_HOME` |

실제 웹캠으로 자리 이탈과 복귀를 촬영하는 최종 시연, 실제 지정 게임의 전면 전환 시연, PythonAnywhere 기말 서버 배포는 추가 확인이 필요합니다.

YOLOv5 원본 출처는 `Edge_System/UPSTREAM.json`에 기록했고 GPL-3.0 라이선스를 따릅니다.
