# 需求010：在本机打包并部署到服务器（Windows PowerShell 5.1 可用）。
# 用法：在仓库根目录执行  .\deploy\package.ps1 -Target test   或   -Target prod（要先切到 main 分支）
#
# 做的事：检查当前分支和远端一致 → 本地打 jar 和前端 dist → 上传到服务器 → 调用服务器上的 deploy.sh。
# 测试不在这里跑：代码推到 test 后 GitHub Actions 已经跑过完整 CI，确认 CI 通过后再执行本脚本。
param(
    [ValidateSet('test', 'prod')]
    [string]$Target = 'test',
    [string]$Server = 'root@82.156.66.244',
    [string]$Key = 'G:\腾讯云服务器秘钥\54132mm.pem'
)
# 不用 Stop：PowerShell 5.1 会把 npm、mvn 写到 stderr 的普通警告当成错误。成败一律看退出码（Check）。
$ErrorActionPreference = 'Continue'
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root

# Windows 自带的 OpenSSH 会因为私钥文件权限过宽而拒绝使用这个 .pem；Git 自带的 ssh/scp 不检查这一点，所以优先用它。
$gitRoot = Split-Path -Parent (Split-Path -Parent (Get-Command git).Source)
$sshExe = Join-Path $gitRoot 'usr\bin\ssh.exe'
$scpExe = Join-Path $gitRoot 'usr\bin\scp.exe'
if (-not (Test-Path $sshExe)) { $sshExe = 'ssh'; $scpExe = 'scp' }

function Step($text) { Write-Host "== $text" -ForegroundColor Cyan }
function Check($what) { if ($LASTEXITCODE -ne 0) { throw "$what 失败（退出码 $LASTEXITCODE）" } }

function Assert-ReleaseJar([string]$Path) {
    $ErrorActionPreference = 'Stop'
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $zip = [System.IO.Compression.ZipFile]::OpenRead($Path)
    try {
        foreach ($entry in $zip.Entries) {
            if ($entry.FullName -match '(^|/)application-local\.(yaml|yml)$') {
                throw "发布包含本机配置：$($entry.FullName)，已停止上传"
            }
        }
    } finally {
        $zip.Dispose()
    }
}

Step "检查分支"
$expected = if ($Target -eq 'prod') { 'main' } else { $Target }
$branch = (git rev-parse --abbrev-ref HEAD).Trim()
if ($branch -ne $expected) { throw "当前在 $branch 分支，部署 $Target 要先 git checkout $expected" }
if (git status --porcelain --untracked-files=no) { throw "有未提交的改动，先提交或还原" }
git fetch -q origin $expected; Check 'git fetch'
$local = (git rev-parse HEAD).Trim()
$remote = (git rev-parse "origin/$expected").Trim()
if ($local -ne $remote) { throw "本地 $expected 和 origin/$expected 不一致，先 git pull 或 git push" }
$version = $local.Substring(0, 12)

Step "打包后端（跳过测试，CI 已经跑过）"
& .\mvnw.cmd -B -q -DskipTests clean package; Check 'mvnw package'
$jar = Get-ChildItem target\li-picture-cloud-*.jar | Where-Object { $_.Name -notlike '*.original' } | Select-Object -First 1

Step "检查发布包不含本机配置"
Assert-ReleaseJar $jar.FullName

Step "打包前端"
Push-Location li-picture-cloud-frontend
try {
    npm ci --no-audit --no-fund | Out-Null; Check 'npm ci'
    $env:VITE_COMPANION_ENABLED = 'true'
    npm run build | Out-Null; Check 'npm run build'
} finally {
    Remove-Item Env:VITE_COMPANION_ENABLED -ErrorAction SilentlyContinue
    Pop-Location
}
$out = Join-Path $root 'target\deploy'
New-Item -ItemType Directory -Force $out | Out-Null
tar -czf "$out\dist.tar.gz" -C li-picture-cloud-frontend\dist .; Check 'tar'
Copy-Item $jar.FullName "$out\app.jar" -Force -ErrorAction Stop
Copy-Item li-picture-cloud-frontend\nginx.conf "$out\nginx.conf" -Force
Set-Content -Path "$out\VERSION" -Value $version -NoNewline -Encoding ascii

Step "上传到服务器"
$appDir = if ($Target -eq 'prod') { '/opt/lipicturecloud' } else { "/opt/lipicturecloud-$Target" }
$remoteDir = "$appDir/artifacts"
& $sshExe -i $Key $Server "mkdir -p $remoteDir"; Check 'ssh mkdir'
& $scpExe -i $Key "$out\app.jar" "$out\dist.tar.gz" "$out\nginx.conf" "$out\VERSION" "${Server}:$remoteDir/"; Check 'scp'

Step "服务器部署"
& $sshExe -i $Key $Server "$appDir/deploy.sh $Target"; Check 'deploy.sh'
Step "完成：$Target 已部署版本 $version"
