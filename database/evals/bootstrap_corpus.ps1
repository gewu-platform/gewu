<#
.SYNOPSIS
    V2.12.0 R1 T1.0：检索评测语料 bootstrap —— 新库一键「上传 → 等索引 → 触发评测」。

.DESCRIPTION
    幂等：已在库（status=2 已索引）的语料文件自动跳过；缺失的按序上传，
    轮询 /api/knowledge/documents 直到全部 status=2（或超时报失败原因），
    最后触发 POST /api/evals/run（检索质量评测 runner，管理端点）。

    语料：database/evals/corpus/（单段中文文档，digest 锚定约束见 README.md）。

.PARAMETER BaseUrl   服务地址（默认 http://127.0.0.1:8081）
.PARAMETER Username  ADMIN 用户名
.PARAMETER Password  ADMIN 密码
.PARAMETER UpdateBaseline  首次记录基线时置 $true（显式，防顺手刷基线）
.PARAMETER TimeoutSeconds  等待索引完成的总时长（默认 600）

.EXAMPLE
    pwsh database/evals/bootstrap_corpus.ps1 -BaseUrl http://127.0.0.1:8081 -Username admin -Password '***' -UpdateBaseline $true
#>
param(
    [string]$BaseUrl = "http://127.0.0.1:8081",
    [Parameter(Mandatory = $true)][string]$Username,
    [Parameter(Mandatory = $true)][string]$Password,
    [bool]$UpdateBaseline = $false,
    [int]$TimeoutSeconds = 600
)

$ErrorActionPreference = "Stop"
$corpusDir = Join-Path $PSScriptRoot "corpus"
if (-not (Test-Path $corpusDir)) { throw "语料目录不存在: $corpusDir" }

# ---------- 0) 登录 ----------
$login = Invoke-RestMethod -Method Post -Uri "$BaseUrl/api/auth/login" -ContentType "application/json" `
    -Body (@{ username = $Username; password = $Password } | ConvertTo-Json)
$token = $login.data.token
if (-not $token) { throw "登录失败: $($login | ConvertTo-Json -Compress)" }
$headers = @{ Authorization = "Bearer $token" }
Write-Host "[bootstrap] 登录成功"

# ---------- 1) 清点在库语料 ----------
$docs = (Invoke-RestMethod -Method Get -Uri "$BaseUrl/api/knowledge/documents?kbId=evals" -Headers $headers).data
$indexed = @{}
foreach ($d in $docs) {
    if ($d.status -eq 2) { $indexed[$d.fileName] = $d.id }
}

# ---------- 2) 上传缺失语料 ----------
$corpusFiles = Get-ChildItem $corpusDir -File | Where-Object { $_.Extension -in ".md", ".txt" }
if (-not $corpusFiles) { throw "语料目录为空: $corpusDir" }
$uploaded = 0
foreach ($f in $corpusFiles) {
    if ($indexed.ContainsKey($f.Name)) {
        Write-Host "[bootstrap] 已在库，跳过: $($f.Name)"
        continue
    }
    Write-Host "[bootstrap] 上传: $($f.Name)"
    # V2.14.0 R4：语料一律上传至评测知识库（kb_id=evals，与用户文档物理分库）
    curl.exe -s -X POST "$BaseUrl/api/knowledge/upload" `
        -H "Authorization: Bearer $token" `
        -F "file=@$($f.FullName);type=text/markdown" `
        -F "kbId=evals" | Out-Null
    if ($LASTEXITCODE -ne 0) { throw "上传失败: $($f.Name)" }
    $uploaded++
}
if ($uploaded -gt 0) {
    Write-Host "[bootstrap] 已上传 $uploaded 篇，等待索引（embedding 可能较慢）..."
    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    while ($true) {
        Start-Sleep -Seconds 5
        $docs = (Invoke-RestMethod -Method Get -Uri "$BaseUrl/api/knowledge/documents?kbId=evals" -Headers $headers).data
        $pending = @()
        foreach ($f in $corpusFiles) {
            $row = $docs | Where-Object { $_.fileName -eq $f.Name } | Select-Object -First 1
            if (-not $row) { throw "上传后未找到文档记录: $($f.Name)" }
            if ($row.status -eq 3) { throw "文档索引失败: $($f.Name) 原因: $($row.errorMsg)" }
            if ($row.status -ne 2) { $pending += $f.Name }
        }
        if (-not $pending) { break }
        if ((Get-Date) -gt $deadline) { throw "等待索引超时，仍未完成: $($pending -join ', ')" }
        Write-Host "[bootstrap] 索引中: $($pending -join ', ')"
    }
}
Write-Host "[bootstrap] 语料全部就绪（共 $($corpusFiles.Count) 篇）"

# ---------- 3) 触发评测 ----------
$evalUrl = "$BaseUrl/api/evals/run?updateBaseline=$($UpdateBaseline.ToString().ToLower())"
$report = Invoke-RestMethod -Method Post -Uri $evalUrl -Headers $headers
$gatePassed = ($report.message -notlike "*门禁未通过*")
Write-Host "[bootstrap] 评测完成: pathMode=$($report.data.pathMode) recall@4=$($report.data.recallAt4) mrr=$($report.data.mrr)"
if ($report.data.baselineComparison) {
    Write-Host "[bootstrap] 门禁: passed=$($report.data.baselineComparison.passed) baselineRecall@4=$($report.data.baselineComparison.baselineRecallAt4) drop=$($report.data.baselineComparison.recallDrop)"
}
if (-not $gatePassed) { exit 1 }   # 门禁失败 → 非零退出码
exit 0
