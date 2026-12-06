$ErrorActionPreference = 'Stop'
$taskRoot = Split-Path -Parent $PSScriptRoot
Set-Location -LiteralPath $taskRoot
if (-not (Test-Path -LiteralPath '.venv/Scripts/python.exe')) {
    python -m venv .venv
    if ($LASTEXITCODE -ne 0) { throw 'Python 3.10+ is required.' }
}
& '.venv/Scripts/python.exe' -m pip install -r Service_System/requirements-lock.txt
if ($LASTEXITCODE -ne 0) { throw 'Server dependencies failed.' }
& '.venv/Scripts/python.exe' Service_System/manage.py migrate --noinput
if ($LASTEXITCODE -ne 0) { throw 'Migration failed.' }
& '.venv/Scripts/python.exe' Service_System/manage.py bootstrap_demo --no-images
if ($LASTEXITCODE -ne 0) { throw 'Local account initialization failed.' }
Write-Output 'Ready. Run scripts/start-focus-server.ps1. Credentials: .runtime/demo-credentials.json'
