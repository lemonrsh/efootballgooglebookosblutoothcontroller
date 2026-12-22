# Efootball Google book controller

An Android app that turns a phone into a Bluetooth keyboard with football-game style touch controls.
Unofficial; not affiliated with or endorsed by Konami.

## Features
- Joystick (W A S D) and four buttons: Pass, Through, Dash, Clear
- Tap inside a button's inner circle for its main key; tap the ring around it for an arrow key, or swipe out of the circle for both
- Edit mode: reassign keys, move and resize controls, change transparency
- 40 ms vibration and swipe trail

## Requirements
Android 9 or newer, on a phone that supports the Bluetooth HID Device profile.
The receiving device needs its own key mapper to turn key presses into game touches.

## Build
On Debian or Ubuntu, install the packages listed at the top of `build.sh`, then run `./build.sh`.
