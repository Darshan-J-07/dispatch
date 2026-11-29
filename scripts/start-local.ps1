param(
    [Parameter(Mandatory)][string]$RuntimeDirectory,
    [Parameter(Mandatory)][string]$JdbcUrl,
    [int]$RedisPort = 6379,
    [int]$ApiPort = 8080,
    [int]$ManagementPort = 9091,
    [ValidateRange(1,8)][int]$Workers = 2,
    [ValidateRange(1,8)][int]$FirstWorker = 1,
    [ValidateSet('all','api','scheduler','workers')][string]$Role = 'all',
    [switch]$SeparateScheduling
)
$ErrorActionPreference = 'Stop'
if (-not $env:JAVA_HOME) { throw 'Set JAVA_HOME to an existing Java 21 installation.' }
if ($Role -in @('all','api') -and -not $env:ADMIN_PASSWORD) { throw 'Set ADMIN_PASSWORD for the isolated local database.' }
if ($FirstWorker + $Workers - 1 -gt 8) { throw 'Worker port offsets must stay within 1–8.' }
$java = Join-Path $env:JAVA_HOME 'bin/java.exe'
$root = (Get-Item -LiteralPath (Join-Path $PSScriptRoot '..')).FullName
$jar = Join-Path $root 'backend/target/dispatch-0.1.0.jar'
if (-not (Test-Path -LiteralPath $jar)) { throw 'Build the backend JAR before running this script.' }
$state = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($RuntimeDirectory)
[void][IO.Directory]::CreateDirectory($state)
$runtimeJar = Join-Path $state ('dispatch-' + [Guid]::NewGuid().ToString('N') + '.jar')
Copy-Item -LiteralPath $jar -Destination $runtimeJar
$env:DATABASE_URL = $JdbcUrl
$env:REDIS_PORT = [string]$RedisPort
$env:SECURE_COOKIES = 'false'

function Start-DispatchProcess {
    param([string]$Name, [string]$Profiles, [int]$Port, [int]$Management)
    $pidFile = Join-Path $state "$Name.pid"
    if (Test-Path -LiteralPath $pidFile) {
        $previous = [int](Get-Content -LiteralPath $pidFile)
        if (Get-Process -Id $previous -ErrorAction SilentlyContinue) { throw "$Name is already running as PID $previous." }
    }
    $env:HOSTNAME = $Name
    $poolSize = if ($Profiles -eq 'worker') {
        if ($env:WORKER_DB_POOL_SIZE) { [int]$env:WORKER_DB_POOL_SIZE } else { 6 }
    } elseif ($Profiles -eq 'scheduler') { 4 } else { 12 }
    $params = @('-Xmx256m', '-XX:ActiveProcessorCount=4', '-Djava.awt.headless=true', '-jar', ('"' + $runtimeJar + '"'),
        "--spring.profiles.active=$Profiles", "--spring.datasource.hikari.maximum-pool-size=$poolSize", "--server.port=$Port", '--server.address=127.0.0.1',
        "--management.server.port=$Management", '--management.server.address=127.0.0.1')
    $process = Start-Process -FilePath $java -ArgumentList $params -WorkingDirectory $root -WindowStyle Hidden -PassThru `
        -RedirectStandardOutput (Join-Path $state "$Name.log") -RedirectStandardError (Join-Path $state "$Name.err")
    $process.Id | Set-Content -LiteralPath $pidFile
    [PSCustomObject]@{ Name = $Name; Pid = $process.Id; ManagementPort = $Management }
}

$apiProfiles = if ($SeparateScheduling) { 'api,delivery,recovery' } else { 'api,scheduler,delivery,recovery' }
if ($Role -in @('all','api')) { Start-DispatchProcess 'api' $apiProfiles $ApiPort $ManagementPort }
if ($Role -eq 'scheduler' -or ($Role -eq 'all' -and $SeparateScheduling)) {
    Start-DispatchProcess 'scheduler' 'scheduler' -1 ($ManagementPort + 10)
}
if ($Role -in @('all','workers')) {
    for ($i = $FirstWorker; $i -lt ($FirstWorker + $Workers); $i++) {
        Start-DispatchProcess "worker-$i" 'worker' -1 ($ManagementPort + $i)
    }
}
