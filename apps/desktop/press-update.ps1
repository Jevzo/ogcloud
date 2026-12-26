# Presses "Update" in the app's own window, for update-test.sh. It goes through Windows' accessibility interface: key
# presses reached the web view on the x64 runner, but not on the ARM one.
$ErrorActionPreference = "Stop"
Add-Type -AssemblyName UIAutomationClient, UIAutomationTypes

$element = [System.Windows.Automation.AutomationElement]
$scope = [System.Windows.Automation.TreeScope]
function Named($name) {
    New-Object System.Windows.Automation.PropertyCondition($element::NameProperty, $name)
}

foreach ($second in 1..60) {
    $window = $element::RootElement.FindFirst($scope::Children, (Named "OgCloud"))
    # The page shows what is in it only once somebody has asked.
    $button = if ($window) { $window.FindFirst($scope::Descendants, (Named "Update")) }
    if ($button) {
        $button.GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern).Invoke()
        exit
    }
    Start-Sleep 1
}
throw "The window has no button called Update"
