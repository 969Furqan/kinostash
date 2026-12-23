# Puts libVLC (the Windows app's video engine) where the installer takes it from. Run it from the repository's folder.
$ErrorActionPreference = "Stop"
$temp = $env:RUNNER_TEMP ? $env:RUNNER_TEMP : [IO.Path]::GetTempPath()
$zip = "$temp\vlc.zip"
# From VideoLAN, or one of its mirrors when that can't be reached: what counts is that it's the very same file.
$have = $false
foreach ($from in "https://download.videolan.org/pub/videolan", "https://get.videolan.org", "https://ftp.fau.de/videolan", "https://ftp.osuosl.org/pub/videolan", "https://mirror.init7.net/videolan") {
  Remove-Item $zip -ErrorAction SilentlyContinue
  curl.exe -fsSL --retry 2 --connect-timeout 20 -o $zip "$from/vlc/3.0.21/win64/vlc-3.0.21-win64.zip"
  if (-not (Test-Path $zip)) { "Not from $from"; continue }
  $have = (Get-FileHash $zip -Algorithm SHA256).Hash.ToLower() -eq "a0b7ec02b50adf6417eed014fb8df50af39690505a4225b85b3dc2ed17d14843"
  if ($have) { "VLC from $from"; break } else { "Not the right file from $from" }
}
if (-not $have) { throw "VLC couldn't be downloaded, or it isn't the file it should be" }
Expand-Archive $zip -DestinationPath "$temp\vlc"
$src = "$temp\vlc\vlc-3.0.21"
$dst = "desktop\resources\windows\vlc"
New-Item -ItemType Directory -Force $dst | Out-Null
Copy-Item "$src\libvlc.dll", "$src\libvlccore.dll" $dst
Copy-Item "$src\plugins" "$dst\plugins" -Recurse
Copy-Item "$src\COPYING.txt" "$dst\VLC-COPYING.txt"
# Keep only what Kinostash needs to play files and http(s) streams; drop VLC's own UI,
# streaming/recording output, encoders, visualisations and disc/capture access.
$p = "$dst\plugins"
"gui","access_output","stream_out","visualization","meta_engine","services_discovery","mux","control","lua","video_splitter" |
  ForEach-Object { Remove-Item -Recurse -Force "$p\$_" -ErrorAction SilentlyContinue }
"libx264_plugin.dll","libx26410b_plugin.dll","libx265_plugin.dll","libschroedinger_plugin.dll","libsdl_image_plugin.dll","libvpx_plugin.dll","libaom_plugin.dll","libzvbi_plugin.dll" |
  ForEach-Object { Remove-Item -Force "$p\codec\$_" -ErrorAction SilentlyContinue }
"libsid_plugin.dll","libgme_plugin.dll" | ForEach-Object { Remove-Item -Force "$p\demux\$_" -ErrorAction SilentlyContinue }
$keepAccess = "libfilesystem_plugin.dll","libhttp_plugin.dll","libhttps_plugin.dll","libidummy_plugin.dll","libimem_plugin.dll","libtcp_plugin.dll","libudp_plugin.dll","libftp_plugin.dll"
Get-ChildItem "$p\access" | Where-Object { $keepAccess -notcontains $_.Name } | Remove-Item -Force
# Rebuild VLC's plugin index for the remaining plugins (faster start-up).
Remove-Item -Force "$p\plugins.dat" -ErrorAction SilentlyContinue
& "$src\vlc-cache-gen.exe" $p; $global:LASTEXITCODE = 0 # an index problem only slows start-up
"Bundled VLC: {0:N1} MB" -f ((Get-ChildItem $dst -Recurse | Measure-Object Length -Sum).Sum / 1MB)
