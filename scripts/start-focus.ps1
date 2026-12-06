param(
    [string]$Server = 'http://127.0.0.1:8003',
    [string]$Apps,
    [int]$Source = 0,
    [switch]$Calibrate,
    [switch]$ConfigureApps,
    [double]$Seconds = 0
)
$ErrorActionPreference = 'Stop'
$taskRoot = Split-Path -Parent $PSScriptRoot
Set-Location -LiteralPath $taskRoot
$taskPython = Join-Path $taskRoot '.venv-edge/Scripts/python.exe'
if (-not (Test-Path -LiteralPath $taskPython)) { throw 'Run scripts/setup-edge.ps1 first.' }
$env:PYTHONUTF8 = '1'
$env:PYTHONIOENCODING = 'utf-8'
$env:YOLOv5_AUTOINSTALL = 'false'
$env:YOLOV5_CONFIG_DIR = Join-Path $taskRoot '.runtime/yolo-config'
$env:MPLCONFIGDIR = Join-Path $taskRoot '.runtime/matplotlib'
$env:OMP_NUM_THREADS = '4'
$taskOptions = @('--server', $Server, '--source', $Source, '--seconds', $Seconds)
if ($Apps) { $taskOptions += @('--apps', $Apps) }
if ($ConfigureApps) { $taskOptions += '--configure-apps' }
if ($Calibrate) { $taskOptions += '--calibrate' }
& $taskPython Edge_System/focus_main.py @taskOptions
exit $LASTEXITCODE
