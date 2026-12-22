$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot
if (!(Test-Path .git) -or (git remote) -or (git status --porcelain)) { throw 'Use a clean, local Git clone without remotes.' }
gh auth status
if ($LASTEXITCODE -ne 0) {
    gh auth login --web --git-protocol https
    if ($LASTEXITCODE -ne 0) { throw 'Sign in failed' }
}
gh auth setup-git
$owner = gh api user --jq '.login'
if (!$owner) { throw 'No GitHub user available' }
$repo = "$owner/tomato-live-java"
git log --oneline --stat
if ((Read-Host "After the brief unlocks, type $repo to publish this history publicly") -ne $repo) { exit 1 }
gh repo create $repo --public --source=. --remote=origin --push
if ($LASTEXITCODE -ne 0) { throw 'Repository creation or push failed. Check GitHub before retrying.' }
git push -u origin main
gh repo view $repo --json url,visibility
