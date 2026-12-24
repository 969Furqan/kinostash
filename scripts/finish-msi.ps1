# Adds a step to the installer that jpackage made: when Kinostash is uninstalled (not when a new version takes its
# place), it first takes back what it told Windows about the links and films it opens (see WindowsLinks.kt).
# Otherwise those links would go on leading to a program that isn't there.
# Usage: finish-msi.ps1 <file.msi>
param([Parameter(Mandatory)] [string] $Msi)
$ErrorActionPreference = "Stop"
function Invoke-On($it, $what, $with = @()) { $it.GetType().InvokeMember($what, "InvokeMethod", $null, $it, $with) }
$db = Invoke-On (New-Object -ComObject WindowsInstaller.Installer) "OpenDatabase" @((Resolve-Path $Msi).Path, 1)
function Rows($sql) {
  $view = Invoke-On $db "OpenView" @($sql); Invoke-On $view "Execute" | Out-Null
  if ($sql -like "SELECT*") { while ($row = Invoke-On $view "Fetch") { $row.GetType().InvokeMember("StringData", "GetProperty", $null, $row, @(1)) } }
  Invoke-On $view "Close" | Out-Null
}
# The folder it's installed in, as the installer looks it up to clear it.
$folder = @(Rows 'SELECT `Property` FROM `AppSearch`')
if ($folder.Count -ne 1) { throw "Which of these is the folder? $folder" }
# 98: a program (34), whatever comes of it (64). 1390: just before the installer looks which files are in use (1400).
Rows "INSERT INTO ``CustomAction`` (``Action``, ``Type``, ``Source``, ``Target``) VALUES ('ForgetLinks', 98, 'LocalAppDataFolder', '`"[$($folder[0])]Kinostash.exe`" --uninstalling')"
Rows "INSERT INTO ``InstallExecuteSequence`` (``Action``, ``Condition``, ``Sequence``) VALUES ('ForgetLinks', 'REMOVE=`"ALL`" AND NOT UPGRADINGPRODUCTCODE', 1390)"
# The app's classes, prepared on this computer for a quick start (ClassArchive.kt). They aren't the installer's own files,
# so it's told to take them along, also when a new version takes the place of this one (2: when it's removed).
$app = @(Rows "SELECT ``Directory`` FROM ``Directory`` WHERE ``DefaultDir`` = 'app'")
if ($app.Count -ne 1) { throw "Which of these is the app's folder? $app" }
$part = @(Rows "SELECT ``Component_`` FROM ``RemoveFile`` WHERE ``DirProperty`` = '$($app[0])'") + @(Rows "SELECT ``Component`` FROM ``Component`` WHERE ``Directory_`` = '$($app[0])'") | Select-Object -First 1
Rows "INSERT INTO ``RemoveFile`` (``FileKey``, ``Component_``, ``FileName``, ``DirProperty``, ``InstallMode``) VALUES ('PreparedClasses', '$part', '*.jsa', '$($app[0])', 2)"
Invoke-On $db "Commit" | Out-Null
"Uninstall step: " + (Rows "SELECT ``Target`` FROM ``CustomAction`` WHERE ``Action`` = 'ForgetLinks'") + ", if " + (Rows "SELECT ``Condition`` FROM ``InstallExecuteSequence`` WHERE ``Action`` = 'ForgetLinks'")
"Taken along: " + (Rows "SELECT ``FileName`` FROM ``RemoveFile`` WHERE ``FileKey`` = 'PreparedClasses'") + " in $($app[0]), with $part"
