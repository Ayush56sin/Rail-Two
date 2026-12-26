# Local, loopback-only demo using the packaged API and Angular build.
param(
    [string]$PgBin = 'C:\Program Files\PostgreSQL\17\bin',
    [int]$DbPort = 55486,
    [int]$HttpPort = 8080,
    [string]$Directory = (Join-Path $PSScriptRoot '.local/demo'),
    [switch]$SmokeTest,
    [switch]$BookingTest
)
$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
$data = Join-Path $directory 'pg'
$secret = Join-Path $directory 'pw'
$jar = Join-Path $root 'backend/target/loco-0.1.0.jar'
$web = Join-Path $root 'frontend/dist/loco/browser'
$java = if ($env:JAVA_HOME) {
    Join-Path $env:JAVA_HOME 'bin/java.exe'
} elseif (Get-Command java.exe -ErrorAction SilentlyContinue) {
    (Get-Command java.exe).Source
} elseif (Test-Path 'C:\Program Files\Java\jdk-27.0.1.1\bin\java.exe') {
    'C:\Program Files\Java\jdk-27.0.1.1\bin\java.exe'
} else { 'java.exe' }
if (!(Test-Path $jar) -or !(Test-Path "$web/index.html")) { throw 'Build backend and frontend first. See LOCO.md.' }
if (!(Test-Path "$PgBin/pg_ctl.exe")) { throw 'Provide the PostgreSQL bin directory with -PgBin.' }
if (!(Test-Path $data)) {
    New-Item -ItemType Directory -Force -Path $directory | Out-Null
    if (!(Test-Path $secret)) { Set-Content -LiteralPath $secret -Value ([guid]::NewGuid().ToString('N')) -Encoding ascii }
    & "$PgBin/initdb.exe" -D $data -U loco --auth=scram-sha-256 "--pwfile=$secret" -E UTF8 --locale=C
    if ($LASTEXITCODE) { throw 'Local PostgreSQL initialization failed.' }
}
if (!(Test-Path $secret)) { throw 'Local database password is missing.' }
$oldKey = $env:LOCO_DATA_KEY
$oldOperatorCode = $env:LOCO_OPERATOR_CODE
$keyFile = Join-Path $Directory 'data-key'
if (!(Test-Path $keyFile)) {
    Set-Content -LiteralPath $keyFile -Value ([guid]::NewGuid().ToString('N') + [guid]::NewGuid().ToString('N')) -Encoding ascii
}
$oldUrl,$oldUser,$oldPassword = $env:LOCO_DB_URL,$env:LOCO_DB_USER,$env:LOCO_DB_PASSWORD
& "$PgBin/pg_ctl.exe" -D $data -l "$directory/pg.log" -o "-p $DbPort -h 127.0.0.1" start
if ($LASTEXITCODE) { throw "Could not start the dedicated demo database. Check $directory/pg.log." }
try {
    $env:LOCO_OPERATOR_CODE=[guid]::NewGuid().ToString('N')
    Set-Content -LiteralPath "$directory/operator-code.txt" -Value $env:LOCO_OPERATOR_CODE -Encoding ascii
    Write-Host "Operator access code for this launch is in $directory/operator-code.txt"
    $env:LOCO_DATA_KEY=Get-Content -LiteralPath $keyFile
    $env:LOCO_DB_URL="jdbc:postgresql://127.0.0.1:$DbPort/postgres"
    $env:LOCO_DB_USER='loco'
    $env:LOCO_DB_PASSWORD=Get-Content -LiteralPath $secret
    $static = ([uri]::new("$web/")).AbsoluteUri
    Write-Host "When startup completes, open http://127.0.0.1:$HttpPort/"
    if ($SmokeTest -or $BookingTest) {
        $api = Start-Process -FilePath $java -ArgumentList '-jar', ('"'+$jar+'"'), '--spring.profiles.active=demo', "--server.port=$HttpPort", "--spring.web.resources.static-locations=$static" -WindowStyle Hidden -PassThru -RedirectStandardOutput "$directory/api.log" -RedirectStandardError "$directory/api.err"
        try {
            for ($i=0; $i -lt 180 -and !$api.HasExited; $i++) {
                if (Select-String -Path "$directory/api.log" -Quiet -Pattern 'Started LocoApplication') { break }
                Start-Sleep -Seconds 1
            }
            if ($api.HasExited) { throw 'Startup failed. See api.log.' }
            if ($i -eq 180) { throw 'Startup timed out. See api.log.' }
            $base="http://127.0.0.1:$HttpPort"
            if ((Invoke-WebRequest "$base/" -UseBasicParsing).Content -notmatch 'loco-app') { throw 'Missing UI' }
            if ((Invoke-WebRequest "$base/main.js" -UseBasicParsing).StatusCode -ne 200) { throw 'Missing JS' }
            if ((Invoke-RestMethod "$base/api/v1/stations").Count -lt 135) { throw 'Missing regional stations' }
            Write-Host 'Angular, Spring Boot and PostgreSQL smoke test passed.'
            if ($BookingTest) {
                & node "$root/backend/tests/booking.mjs" $base
                if ($LASTEXITCODE) { throw 'Booking integration tests failed.' }
            }
        } finally {
            if (!$api.HasExited) { Stop-Process -Id $api.Id }
        }
    } else {
        & $java -jar $jar '--spring.profiles.active=demo' "--server.port=$HttpPort" "--spring.web.resources.static-locations=$static"
        if ($LASTEXITCODE) { throw 'LOCO exited with an error.' }
    }
} finally {
    $env:LOCO_OPERATOR_CODE=$oldOperatorCode
    $env:LOCO_DATA_KEY=$oldKey
    $env:LOCO_DB_URL,$env:LOCO_DB_USER,$env:LOCO_DB_PASSWORD = $oldUrl,$oldUser,$oldPassword
    & "$PgBin/pg_ctl.exe" -D $data stop
}
