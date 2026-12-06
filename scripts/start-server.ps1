param([int]$Port = 8002)
$ErrorActionPreference = 'Stop'
Set-Location -LiteralPath (Split-Path -Parent $PSScriptRoot)
& '.\.venv\Scripts\python.exe' Service_System/manage.py runserver "0.0.0.0:$Port"
