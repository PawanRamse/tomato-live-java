$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot
if (!$env:JWT_SECRET) { $env:JWT_SECRET = [guid]::NewGuid().ToString('N') + [guid]::NewGuid().ToString('N') }
if (!$env:WEBHOOK_SECRET) { $env:WEBHOOK_SECRET = [guid]::NewGuid().ToString('N') }
$env:ENABLE_EVAL = 'true'
mvn -B -ntp package
if ($LASTEXITCODE -ne 0) { throw 'Build failed' }
java -jar target/tomato-live-1.0.0.jar --server.address=127.0.0.1
