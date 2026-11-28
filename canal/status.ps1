$runtimeDir = Join-Path (Resolve-Path (Join-Path $PSScriptRoot '..')).Path '.runtime\canal'
$pidPath = Join-Path $runtimeDir 'canal.pid'

if (Test-Path -LiteralPath $pidPath) {
    $canalPid = 0
    if ([int]::TryParse((Get-Content -Raw $pidPath), [ref]$canalPid)) {
        $process = Get-Process -Id $canalPid -ErrorAction SilentlyContinue
        if ($process) {
            Write-Output "Canal process is running (PID $canalPid)."
        } else {
            Write-Output "Canal PID file is stale (PID $canalPid)."
        }
    }
} else {
    Write-Output 'Canal PID file not found.'
}

netstat -ano | Select-String 'LISTENING' | Select-String ':(11111|11110)\s'
