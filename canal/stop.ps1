$ErrorActionPreference = 'Stop'
$runtimeDir = Join-Path (Resolve-Path (Join-Path $PSScriptRoot '..')).Path '.runtime\canal'
$pidPath = Join-Path $runtimeDir 'canal.pid'

if (-not (Test-Path -LiteralPath $pidPath)) {
    Write-Output 'Canal PID file not found; Canal is already stopped.'
    exit 0
}

$canalPid = 0
if ([int]::TryParse((Get-Content -Raw $pidPath), [ref]$canalPid)) {
    $process = Get-Process -Id $canalPid -ErrorAction SilentlyContinue
    if ($process) {
        Stop-Process -Id $canalPid
        $process.WaitForExit(10000)
        if (-not $process.HasExited) {
            throw "Canal process $canalPid did not exit within 10 seconds."
        }
        Write-Output "Stopped Canal process $canalPid."
    }
}
Remove-Item -LiteralPath $pidPath -Force
