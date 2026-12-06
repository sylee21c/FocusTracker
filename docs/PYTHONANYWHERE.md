# PythonAnywhere 기말 서버 배포

배포 패키지는 `artifacts/focustracker-server.zip`입니다. PythonAnywhere Files에 올려 별도 `~/FocusTracker` 폴더에 풉니다.

```bash
mkdir -p ~/FocusTracker
unzip -o ~/focustracker-server.zip -d ~/FocusTracker
cd ~/FocusTracker
PYTHON_BIN=python3.13 bash Service_System/deploy/setup_pythonanywhere.sh --domain blackponge.pythonanywhere.com
.venv/bin/python Service_System/manage.py createsuperuser
```

Web에서 Python 버전은 가상환경과 맞춥니다. Source code와 Working directory는 `/home/blackponge/FocusTracker/PhotoBlogServer`, Virtualenv는 `/home/blackponge/FocusTracker/.venv`를 지정합니다.

Web의 WSGI configuration file은 생성된 `.runtime/pythonanywhere_wsgi.py`를 읽도록 설정합니다.

```python
from pathlib import Path
config = Path('/home/blackponge/FocusTracker/.runtime/pythonanywhere_wsgi.py')
exec(compile(config.read_text(encoding='utf-8'), str(config), 'exec'))
```

Static files의 `/static/`은 `/home/blackponge/FocusTracker/Service_System/staticfiles`, `/media/`는 `/home/blackponge/FocusTracker/Service_System/media`에 연결하고 Reload합니다.

`https://blackponge.pythonanywhere.com/api/focus/health/`에서 `service`가 `FocusTracker`인지 확인합니다. PC와 Android에 같은 클라우드 계정을 사용합니다.

PC의 인증 토큰은 해당 서버의 `/api/token/`에서 발급받아 현재 PowerShell의 `FOCUS_TOKEN` 환경변수로 설정합니다. 이어서 실행합니다.

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\start-focus.ps1 -Server "https://blackponge.pythonanywhere.com" -Apps "notepad.exe"
```

Android 설정에도 같은 HTTPS 주소를 입력합니다. 앱에서 세션 시작, PC의 상태 반영, 자리 비움 사진 조회, 휴식 및 종료 후 합계를 확인합니다.

기존 공통평가 서비스와 같은 도메인을 사용하면 Web 설정 변경 시 기말 서버가 서비스됩니다. 이 문서는 배포 절차이며 현재 프로젝트의 실제 클라우드 배포 상태는 검증 결과에서 확인합니다.
