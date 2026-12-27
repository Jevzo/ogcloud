# Saves a picture of the whole screen, for update-test.sh.
param([Parameter(Mandatory)][string]$Path)
$ErrorActionPreference = "Stop"
Add-Type -AssemblyName System.Drawing, System.Windows.Forms

$screen = [System.Windows.Forms.SystemInformation]::VirtualScreen
$picture = New-Object System.Drawing.Bitmap $screen.Width, $screen.Height
$canvas = [System.Drawing.Graphics]::FromImage($picture)
$canvas.CopyFromScreen($screen.Location, [System.Drawing.Point]::Empty, $screen.Size)
$picture.Save($Path)
