$ErrorActionPreference = 'Stop'

$desktop = $PSScriptRoot
$repo = Split-Path -Parent $desktop
$build = Join-Path $repo 'build/windows-fast'
$output = Join-Path $build 'Release'
$core = Join-Path $desktop 'core/build/bin/mingwX64/debugShared/fjcore.dll'

$cmake = (Get-Command cmake.exe -ErrorAction SilentlyContinue).Source
if (-not $cmake) {
    $cmake = 'C:/Program Files/Microsoft Visual Studio/18/Community/Common7/IDE/CommonExtensions/Microsoft/CMake/CMake/bin/cmake.exe'
}

Push-Location $repo
try {
    & ./gradlew.bat --offline :desktopNativeCore:linkDebugSharedMingwX64 '-Pfetchjet.nativeDesktop=true'
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

    if (-not (Test-Path -LiteralPath (Join-Path $build 'CMakeCache.txt'))) {
        & $cmake -S $desktop -B $build -G 'Visual Studio 18 2026' -A x64 -DFJ_CORE_KIND=debugShared
        if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    }
    & $cmake --build $build --config Release -- /nodeReuse:false
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

    & $cmake -E copy_if_different $core (Join-Path $output 'fjcore.dll')
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

    Write-Host "Windows development build: $output\FetchJet.exe"
} finally {
    Pop-Location
}
