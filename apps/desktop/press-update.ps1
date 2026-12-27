# Presses "Update" in the app's own window until that is taken, for update-test.sh. It goes through Windows'
# accessibility interface: key presses reached the web view on the x64 runner, but not on the ARM one.
$ErrorActionPreference = "Stop"
Add-Type -AssemblyName UIAutomationClient, UIAutomationTypes

$element = [System.Windows.Automation.AutomationElement]
$scope = [System.Windows.Automation.TreeScope]
function Named($name) {
    New-Object System.Windows.Automation.PropertyCondition($element::NameProperty, $name)
}

$presses = 0
foreach ($second in 1..60) {
    try {
        $window = $element::RootElement.FindFirst($scope::Children, (Named "OgCloud"))
        # The page shows what is in it only once somebody has asked.
        $button = if ($window) { $window.FindFirst($scope::Descendants, (Named "Update")) }
        if ($button -and $button.Current.IsEnabled) {
            # On a machine's first start, a press the moment the button is there often gives it the focus, but the page no
            # click. Asking above whether it takes one was enough to help; the next round makes sure.
            $button.GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern).Invoke()
            $presses++
        } elseif ($presses) {
            Write-Output "Pressed Update, $presses times until it was taken"
            exit
        }
    } catch {
        # Once it is pressed, the window may close at any moment.
        if (-not $presses) { throw }
    }
    Start-Sleep 1
}
throw "The window has no button called Update that takes a press, after $presses of them"
