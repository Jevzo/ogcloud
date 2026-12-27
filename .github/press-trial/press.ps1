$ErrorActionPreference = "Stop"
Add-Type -AssemblyName UIAutomationClient, UIAutomationTypes
$element = [System.Windows.Automation.AutomationElement]
$scope = [System.Windows.Automation.TreeScope]
function Named($name) { New-Object System.Windows.Automation.PropertyCondition($element::NameProperty, $name) }
function Say($what) { Write-Output ("[{0:HH:mm:ss.fff}] PRESS {1}" -f (Get-Date).ToUniversalTime(), $what) }
foreach ($second in 1..60) {
    $window = $element::RootElement.FindFirst($scope::Children, (Named "OgCloud"))
    $button = if ($window) { $window.FindFirst($scope::Descendants, (Named "Update")) }
    Say "look $second window=$($null -ne $window) button=$($null -ne $button)"
    if ($button) {
        $it = $button.Current
        Say "type=$($it.ControlType.ProgrammaticName) framework=$($it.FrameworkId) class='$($it.ClassName)' at=$($it.BoundingRectangle) enabled=$($it.IsEnabled) offscreen=$($it.IsOffscreen) focused=$($it.HasKeyboardFocus)"
        $button.GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern).Invoke()
        Say "invoked"
        exit
    }
    Start-Sleep 1
}
throw "The window has no button called Update"
