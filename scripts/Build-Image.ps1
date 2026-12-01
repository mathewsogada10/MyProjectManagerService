param([string]$Tag = 'project-finance:1.0')
$ErrorActionPreference = 'Stop'
$backend = Split-Path -Parent $PSScriptRoot
$context = Split-Path -Parent $backend
docker build --file (Join-Path $backend 'Dockerfile') --tag $Tag $context
if ($LASTEXITCODE -ne 0) { throw 'Application image build failed.' }
