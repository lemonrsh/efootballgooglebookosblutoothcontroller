# Efootball Google book controller

An Android app that turns a phone into a Bluetooth or same-network Wi-Fi keyboard with football-game style touch controls.
Unofficial; not affiliated with or endorsed by Konami.

## Features
- Joystick (W A S D) and four buttons: Pass, Through, Dash, Clear
- Each button has its main key in the center circle, an empty gap around it, and a separate outer ring with four direct-press arrow keys (no swipe)
- Each button shows the key set for its center button and for each arrow direction
- Connect over **Bluetooth HID** (`PAIR` / `CONNECT`) or **same-network Wi-Fi** (`WIFI`, UDP port 4242)
- EDIT and EXIT need a long press, so a stray touch cannot interrupt a match
- Edit mode: reassign keys, move and resize controls, change transparency (tap a control to select it, tap again to change its key)
- Vibration with its own strength for each button and the joystick (VIBE - / VIBE + in edit mode)

## Connection options
### Bluetooth HID (no root needed)
Android 9 or newer, on a phone that supports the Bluetooth HID Device profile. Tap `PAIR` or `CONNECT` on the phone.

### Same-network Wi-Fi (KernelSU / root on receiving device)
Put both devices on the same Wi-Fi (or connect the Googlebook to your phone's hotspot), then run one of the two receivers on the Googlebook:
1. **Receiver app (`efootball-wifi-receiver.apk`, `receiver-app/`):** install on the Googlebook, tap `START`, grant KernelSU root, then tap `WIFI` on the phone controller and pick the device (or enter the IP shown on the receiver screen).
2. **Python script (`receiver/wifi_hid_receiver.py`):** zero-dependency alternative for Termux+KernelSU, ChromeOS Developer Mode, or Linux:
   ```sh
   su -c "python3 receiver/wifi_hid_receiver.py"
   ```

Both receivers create a virtual hardware keyboard through `/dev/uhid`, so key mappers see it just like Bluetooth. If no packet arrives for 3 seconds, all keys are released automatically.

The receiving device needs its own key mapper to turn key presses into game touches.

## Build
On Debian or Ubuntu, install the packages listed at the top of `build.sh`, then run:
- `./build.sh` (builds `build/efootball-google-book-controller.apk`)
- `./receiver-app/build.sh` (builds `receiver-app/build/efootball-wifi-receiver.apk`)
