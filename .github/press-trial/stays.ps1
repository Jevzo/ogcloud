# press-update.ps1, but half a second with the client staying after the press.
$ErrorActionPreference = "Stop"
Add-Type -AssemblyName UIAutomationClient, UIAutomationTypes
$element = [System.Windows.Automation.AutomationElement]
$scope = [System.Windows.Automation.TreeScope]
function Named($name) {
    New-Object System.Windows.Automation.PropertyCondition($element::NameProperty, $name)
}
foreach ($second in 1..60) {
    $window = $element::RootElement.FindFirst($scope::Children, (Named "OgCloud"))
    $button = if ($window) { $window.FindFirst($scope::Descendants, (Named "Update")) }
    if ($button) {
        $button.GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern).Invoke()
        Start-Sleep -Milliseconds 500
        exit
    }
    Start-Sleep 1
}
throw "The window has no button called Update"
