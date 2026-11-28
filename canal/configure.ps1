param(
    [string]$CanalHome = 'E:\canal_deployer',
    [Parameter(Mandatory = $true)]
    [string]$MySqlPassword,
    [string]$CanalClientPassword = 'canal'
)

$ErrorActionPreference = 'Stop'
$templatePath = Join-Path $PSScriptRoot 'templates\instance.properties'
$propertiesPath = Join-Path $CanalHome 'conf\example\instance.properties'
$serverPropertiesPath = Join-Path $CanalHome 'conf\canal.properties'

foreach ($path in @($templatePath, $propertiesPath, $serverPropertiesPath)) {
    if (-not (Test-Path -LiteralPath $path)) {
        throw "Required Canal file not found: $path"
    }
}

$instanceProperties = Get-Content -Raw -Encoding UTF8 $templatePath
$instanceProperties = $instanceProperties.Replace('{{MYSQL_PASSWORD}}', $MySqlPassword)
[System.IO.File]::WriteAllText(
    $propertiesPath,
    $instanceProperties,
    [System.Text.UTF8Encoding]::new($false)
)

$serverProperties = Get-Content -Raw -Encoding UTF8 $serverPropertiesPath
$sha1 = [System.Security.Cryptography.SHA1]::Create()
$passwordBytes = [System.Text.Encoding]::UTF8.GetBytes($CanalClientPassword)
$passwordStageOne = $sha1.ComputeHash($passwordBytes)
$canalPasswordHash = ([System.BitConverter]::ToString($sha1.ComputeHash($passwordStageOne))).Replace('-', '').ToLowerInvariant()
$sha1.Dispose()
$serverProperties = [regex]::Replace(
    $serverProperties,
    '(?m)^\s*#?\s*canal\.user\s*=.*$',
    'canal.user = canal'
)
$serverProperties = [regex]::Replace(
    $serverProperties,
    '(?m)^\s*#?\s*canal\.passwd\s*=.*$',
    "canal.passwd = $canalPasswordHash"
)
[System.IO.File]::WriteAllText(
    $serverPropertiesPath,
    $serverProperties,
    [System.Text.UTF8Encoding]::new($false)
)

Write-Output "Configured Canal destination 'example' to read dingping.tb_shop from $CanalHome."
