# Builds models\kaggle_bsec (hard links, no copying) = the one private Kaggle dataset kaggle_bsec512.ipynb needs, then prints the upload command.
# Run from the repository root:  powershell -File training\prepare_kaggle_bsec.ps1
$ErrorActionPreference = 'Stop'
$dest = 'models\kaggle_bsec'
New-Item -ItemType Directory -Force $dest | Out-Null
foreach ($f in @(@('board_pack.zip', 'board_pack.bin'), @('board_pack2.zip', 'board_pack2.bin'), @('dart_labels.json', 'dart_labels.json'), @('extra_imgs.tar', 'extra_imgs.tar'))) {
    $target = Join-Path $dest $f[1]
    if (-not (Test-Path $target)) { New-Item -ItemType HardLink -Path $target -Target (Join-Path 'models' $f[0]) | Out-Null }
}
Set-Content (Join-Path $dest 'dataset-metadata.json') '{"title": "open-darts-bsec", "id": "YOUR_KAGGLE_USERNAME/open-darts-bsec", "licenses": [{"name": "CC0-1.0"}]}'
Get-ChildItem $dest | Select-Object Name, @{n = 'MB'; e = { [int]($_.Length / 1MB) } }
Write-Host 'Edit the id in dataset-metadata.json, then:  kaggle datasets create -p models\kaggle_bsec   (the dataset is private by default; keep it private: own photos + DeepDarts/DartScribe)'
