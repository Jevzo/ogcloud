-- Presses "Update" in the app's own window, for update-test.sh. It goes through macOS' accessibility interface, since
-- the runner's key presses did not reach the web view.
tell application "System Events" to tell process "ogcloud-desktop"
	set frontmost to true
	repeat 30 times
		try
			repeat with candidate in (get entire contents of window 1)
				try
					if role of candidate is "AXButton" and "Update" is in {name of candidate, description of candidate} then
						perform action "AXPress" of candidate
						return
					end if
				end try
			end repeat
		end try
		delay 1
	end repeat
	error "The window has no button called Update"
end tell
