$ErrorActionPreference = "Continue"
$tc = "D:\1\flclash\.local-toolchain"
$env:JAVA_HOME = "$tc\jdk17"
$env:ANDROID_HOME = "$tc\android-sdk"
$env:ANDROID_SDK_ROOT = "$tc\android-sdk"
$env:ANDROID_NDK_HOME = "$tc\android-sdk\ndk\27.2.12479018"
$toolsBin = "D:\1\flclash\android-x6d\build-core-tools"
New-Item -ItemType Directory -Force -Path $toolsBin, "$toolsBin\gocache" | Out-Null
$env:GOCACHE = "$toolsBin\gocache"
$env:PATH = "$toolsBin;$tc\jdk17\bin;$tc\go\bin;$tc\android-sdk\platform-tools;$env:PATH"

$coreDir = "D:\1\flclash\core"
$outAar = "$toolsBin\core.aar"

Set-Location $coreDir
Write-Host "1. Building gomobile & gobind..."
& "$tc\go\bin\go.exe" build -o "$toolsBin\" golang.org/x/mobile/cmd/gomobile golang.org/x/mobile/cmd/gobind
if ($LASTEXITCODE -ne 0) { throw "Failed to build gomobile/gobind" }

$godebug = (& "$tc\go\bin\go.exe" list -f "{{.DefaultGODEBUG}}" ./cmd/core).Trim()
Write-Host "DefaultGODEBUG: $godebug"

Write-Host "2. Running gomobile bind for android/arm64 (androidapi=21)..."
& "$toolsBin\gomobile.exe" bind `
  "-trimpath" `
  "-target=android/arm64" `
  "-androidapi=21" `
  "-javapkg=com.follow.clash.core" `
  "-tags=with_gvisor" `
  "-ldflags=-w -s -X=github.com/metacubex/mihomo/constant.Version=v1.19.34 -X=runtime.godebugDefault=$godebug" `
  "-o" $outAar `
  "./mobile"
if ($LASTEXITCODE -ne 0) { throw "gomobile bind failed" }

Write-Host "3. Extracting libclash.so and patching go/Seq.class..."
$jniDst = "D:\1\flclash\android-x6d\app\src\main\jniLibs\arm64-v8a"
$libsDst = "D:\1\flclash\android-x6d\app\libs"
New-Item -ItemType Directory -Force -Path $jniDst, $libsDst | Out-Null

Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [System.IO.Compression.ZipFile]::OpenRead($outAar)
try {
  $soEntry = $zip.GetEntry("jni/arm64-v8a/libgojni.so")
  if (-not $soEntry) { throw "Missing jni/arm64-v8a/libgojni.so in core.aar" }
  [System.IO.Compression.ZipFileExtensions]::ExtractToFile($soEntry, "$jniDst\libclash.so", $true)

  $jarEntry = $zip.GetEntry("classes.jar")
  if (-not $jarEntry) { throw "Missing classes.jar in core.aar" }
  $rawJar = "$toolsBin\classes_raw.jar"
  [System.IO.Compression.ZipFileExtensions]::ExtractToFile($jarEntry, $rawJar, $true)
} finally {
  $zip.Dispose()
}

# Patch go/Seq.class UTF-8 constant "gojni" -> "clash" (same 5-byte length!)
$patchedJar = "$libsDst\core-classes.jar"
if (Test-Path $patchedJar) { Remove-Item $patchedJar -Force }

$inZip = [System.IO.Compression.ZipFile]::OpenRead($rawJar)
$outStream = [System.IO.File]::Create($patchedJar)
$outZip = New-Object System.IO.Compression.ZipArchive($outStream, [System.IO.Compression.ZipArchiveMode]::Create)
$patched = $false
try {
  $oldBytes = [byte[]]@(1, 0, 5, 103, 111, 106, 110, 105) # 0x01 0x00 0x05 "gojni"
  $newBytes = [byte[]]@(1, 0, 5, 99, 108, 97, 115, 104)   # 0x01 0x00 0x05 "clash"
  foreach ($entry in $inZip.Entries) {
    $ms = New-Object System.IO.MemoryStream
    $es = $entry.Open()
    $es.CopyTo($ms)
    $es.Dispose()
    $bytes = $ms.ToArray()
    $ms.Dispose()
    if ($entry.FullName -eq "go/Seq.class") {
      for ($i = 0; $i -le ($bytes.Length - $oldBytes.Length); $i++) {
        $match = $true
        for ($j = 0; $j -lt $oldBytes.Length; $j++) {
          if ($bytes[$i + $j] -ne $oldBytes[$j]) { $match = $false; break }
        }
        if ($match) {
          for ($j = 0; $j -lt $newBytes.Length; $j++) { $bytes[$i + $j] = $newBytes[$j] }
          $patched = $true
          break
        }
      }
    }
    $newEntry = $outZip.CreateEntry($entry.FullName)
    $ns = $newEntry.Open()
    $ns.Write($bytes, 0, $bytes.Length)
    $ns.Dispose()
  }
} finally {
  $outZip.Dispose()
  $outStream.Dispose()
  $inZip.Dispose()
}

if (-not $patched) { throw "Failed to patch go/Seq.class" }
Write-Host "SUCCESS! Built:"
Get-Item "$jniDst\libclash.so", $patchedJar | Select-Object Name, Length
