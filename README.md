# Efootball Google book controller

An Android app that turns a phone into a Bluetooth or same-network Wi-Fi keyboard with football-game style touch controls.
Unofficial; not affiliated with or endorsed by Konami.

## Features
- Two input modes, switched with the `KEYS`/`TOUCH` tool (remembered between sessions):
  - **KEYS** (default): the phone is a Bluetooth HID keyboard, or sends key reports over Wi-Fi to a virtual keyboard.
  - **TOUCH**: the phone simulates real touchscreen touches, for games that take touch input directly (no key mapper needed). The left thumb is a floating stick — the touch follows your finger in the joystick area — and the right buttons are multi-touch taps: press a button's centre to tap that spot, or tap its arrow ring to tap offset toward that side (e.g. a neighbouring game button). Stick + buttons can be held at once, and button positions/sizes edited in EDIT mode are the touch positions, as fractions of the Googlebook screen — drag them over eFootball's own buttons.
- Joystick (W A S D in KEYS mode) and four buttons: Pass, Through, Dash, Clear
- Each button has its main key in the center circle, an empty gap around it, and a separate outer ring with four direct-press arrow keys (no swipe)
- Each button shows the key set for its center button and for each arrow direction
- Connect over **Bluetooth HID** (`PAIR` / `CONNECT`) or **same-network Wi-Fi** (`WIFI`, UDP port 4242)
- EDIT and EXIT need a long press, so a stray touch cannot interrupt a match
- Edit mode: reassign keys, move and resize controls, change transparency (tap a control to select it, tap again to change its key)
- Vibration with its own strength for each button and the joystick (VIBE - / VIBE + in edit mode)

## Connection options
### Bluetooth HID (no root needed)
Android 9 or newer, on a phone that supports the Bluetooth HID Device profile. Tap `PAIR` or `CONNECT` on the phone.
The registered HID device now contains both a keyboard (report 1) and a 5-contact touchscreen (report 2), so TOUCH mode also works over Bluetooth — **unpair and pair again once** after updating so the Googlebook picks up the new descriptor.

### Same-network Wi-Fi (KernelSU / root on receiving device)
Put both devices on the same Wi-Fi (or connect the Googlebook to your phone's hotspot), then run one of the two receivers on the Googlebook:
1. **Receiver app (`efootball-wifi-receiver.apk`, `receiver-app/`):** install on the Googlebook, tap `START`, grant KernelSU root, then tap `WIFI` on the phone controller and pick the device (or enter the IP shown on the receiver screen).
2. **Python script (`receiver/wifi_hid_receiver.py`):** zero-dependency alternative for Termux+KernelSU, ChromeOS Developer Mode, or Linux:
   ```sh
   su -c "python3 receiver/wifi_hid_receiver.py"
   ```

Both receivers create a virtual hardware keyboard through `/dev/uhid`, so key mappers see it just like Bluetooth, plus a virtual 5-contact touchscreen on a second UHID device for TOUCH mode (update the receiver on the Googlebook first — an old receiver just ignores touch packets). If no packet arrives for 3 seconds, all keys and touches are released automatically.

In KEYS mode the receiving device needs its own key mapper to turn key presses into game touches. In TOUCH mode disable the key mapper for the game and let eFootball take the touches directly.

## Build
On Debian or Ubuntu, install the packages listed at the top of `build.sh`, then run:
- `./build.sh` (builds `build/efootball-google-book-controller.apk`)
- `./receiver-app/build.sh` (builds `receiver-app/build/efootball-wifi-receiver.apk`)
