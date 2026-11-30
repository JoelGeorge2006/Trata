# Copies the Trata server into a cloned Hugging Face Space folder.
#   .\deploy\hf-space\make-space.ps1 -Space ..\trata
param([Parameter(Mandatory=$true)][string]$Space)
$ErrorActionPreference = "Stop"
$root = Resolve-Path "$PSScriptRoot\..\.."
New-Item -ItemType Directory -Force "$Space\server" | Out-Null
Copy-Item "$PSScriptRoot\Dockerfile", "$PSScriptRoot\README.md" $Space -Force
foreach ($f in "__init__.py","trata_server.py","analysis.py","storage.py","requirements.txt","responder.html","dash.css","logo.jpg") {
  Copy-Item "$root\server\$f" "$Space\server\$f" -Force
}
"Copied. Now: cd $Space; git add -A; git commit -m 'Trata server'; git push"
