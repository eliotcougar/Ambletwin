# Run after :app:assembleDebug. No phone, emulator, real preferences or network required.
param(
    [string]$Studio = "$env:ProgramFiles\Android\Android Studio",
    [string]$Sdk = "$env:LOCALAPPDATA\Android\Sdk"
)
$ErrorActionPreference = 'Stop'
$project = (Resolve-Path -LiteralPath "$PSScriptRoot\..\..").Path
$build = "$project\app\build\intermediates"
$classes = "$build\built_in_kotlinc\debug\compileDebugKotlin\classes"
$resources = "$build\compile_and_runtime_r_class_jar\debug\processDebugResources\R.jar"
$classpath = "$classes;$resources;$Studio\plugins\Kotlin\kotlinc\lib\kotlin-stdlib.jar;$Studio\plugins\design-tools\lib\layoutlib.jar;$Sdk\platforms\android-37.1\android.jar"
$out = (New-Item -ItemType Directory -Path "$project\build\routine-tests" -Force).FullName
& "$Studio\jbr\bin\javac.exe" -proc:none -cp $classpath -d $out "$PSScriptRoot\Context.java" "$PSScriptRoot\RoutineTest.java" "$PSScriptRoot\ConfigurationTest.java"
if ($LASTEXITCODE) { throw 'Could not compile the routine checks' }
& "$Studio\jbr\bin\java.exe" -Xmx512m -cp "$out;$classpath;$PSScriptRoot" io.github.eliotcougar.ambletwin.RoutineTest
if ($LASTEXITCODE) { throw 'Routine checks failed' }
