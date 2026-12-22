# Lets a Windows program start from any folder. Java looks for its own files through the system's old
# character table, which on an English Windows has no Polish or Greek letters: in the folder of a user
# with such a name, a double-click would do nothing at all. A line in the program's manifest replaces
# that table with UTF-8 (since Windows 10 1903; older versions ignore it).
#
# Usage: utf8-manifest.ps1 <program.exe>
param([Parameter(Mandatory)][string]$exe)
$ErrorActionPreference = 'Stop'

$content = [Text.Encoding]::GetEncoding(28591).GetString([IO.File]::ReadAllBytes($exe))
$manifest = [regex]::Match($content, '(?s)<assembly .*?</assembly>').Value
$end = '</asmv3:windowsSettings>'
if (-not $manifest.Contains($end)) { throw "unexpected manifest in ${exe}: $manifest" }
$setting = '<activeCodePage xmlns="http://schemas.microsoft.com/SMI/2019/WindowsSettings">UTF-8</activeCodePage>'
$data = [Text.Encoding]::UTF8.GetBytes($manifest.Replace($end, $setting + $end))

Add-Type -Namespace Win -Name Resources -MemberDefinition @'
[DllImport("kernel32.dll", CharSet = CharSet.Unicode)] public static extern IntPtr BeginUpdateResource(string file, bool deleteOthers);
[DllImport("kernel32.dll")] public static extern bool UpdateResource(IntPtr update, IntPtr type, IntPtr name, ushort language, byte[] data, int size);
[DllImport("kernel32.dll")] public static extern bool EndUpdateResource(IntPtr update, bool discard);
'@
(Get-Item $exe).IsReadOnly = $false # jpackage protects it
$update = [Win.Resources]::BeginUpdateResource($exe, $false)
# 24: a manifest, 1: the one of the program, 1033: in the language jpackage's has, so that it is replaced
$written = [Win.Resources]::UpdateResource($update, [IntPtr]24, [IntPtr]1, 1033, $data, $data.Length)
if (-not ([Win.Resources]::EndUpdateResource($update, $false) -and $written)) { throw "could not change $exe" }
