# Efootball Google book controller

An Android app that turns a phone into a Bluetooth keyboard with football-game style touch controls.
Unofficial; not affiliated with or endorsed by Konami.

## Features
- Joystick (W A S D) and four buttons: Pass, Through, Dash, Clear
- Each button has its main key in the center circle, an empty gap around it, and a separate outer ring with four direct-press arrow keys (no swipe)
- Each button shows the key set for its center button and for each arrow direction
- EDIT and EXIT need a long press, so a stray touch cannot interrupt a match
- Edit mode: reassign keys, move and resize controls, change transparency (tap a control to select it, tap again to change its key)
- Vibration with its own strength for each button and the joystick (VIBE - / VIBE + in edit mode)

## Requirements
Android 9 or newer, on a phone that supports the Bluetooth HID Device profile.
The receiving device needs its own key mapper to turn key presses into game touches.

## Build
On Debian or Ubuntu, install the packages listed at the top of `build.sh`, then run `./build.sh`.
