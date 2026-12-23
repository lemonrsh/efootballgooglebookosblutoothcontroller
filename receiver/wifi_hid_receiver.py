#!/usr/bin/env python3
"""
Same-network UDP -> /dev/uhid virtual keyboard + touchscreen receiver for Efootball Google book controller.
Zero external dependencies; requires root access to /dev/uhid (KernelSU/su on Android, sudo on Linux/ChromeOS Dev Mode).
Packet type 0x01 carries 8-byte keyboard reports (KEYS mode); type 0x02 carries
31-byte, 5-contact touchscreen reports (TOUCH mode).

Usage:
  su -c "python3 wifi_hid_receiver.py [port] [name]"
  sudo python3 wifi_hid_receiver.py [port] [name]
"""
import os
import select
import signal
import socket
import struct
import sys
import time

UHID_EVENT_SIZE = 4380
UHID_DESTROY = 1
UHID_GET_REPORT = 9
UHID_GET_REPORT_REPLY = 10
UHID_CREATE2 = 11
UHID_INPUT2 = 12
UHID_SET_REPORT = 13
UHID_SET_REPORT_REPLY = 14
BUS_BLUETOOTH = 0x05
UHID_INPUT_REPORT = 2
DEAD_SEC = 3.0

DESC = bytes([
    0x05,0x01, 0x09,0x06, 0xA1,0x01, 0x85,0x01,
    0x05,0x07, 0x19,0xE0, 0x29,0xE7, 0x15,0x00, 0x25,0x01, 0x75,0x01, 0x95,0x08, 0x81,0x02,
    0x95,0x01, 0x75,0x08, 0x81,0x01,
    0x95,0x06, 0x75,0x08, 0x15,0x00, 0x25,0x65, 0x19,0x00, 0x29,0x65, 0x81,0x00,
    0xC0,
])

TOUCH_LEN = 31
TOUCH_CONTACTS = 5
TOUCH_CONTACT_ITEMS = bytes([
    0x05,0x0D, 0x09,0x51, 0x15,0x00, 0x25,0x04, 0x75,0x08, 0x95,0x01, 0x81,0x02,
    0x09,0x42, 0x15,0x00, 0x25,0x01, 0x75,0x01, 0x95,0x01, 0x81,0x02,
    0x09,0x32, 0x15,0x00, 0x25,0x01, 0x75,0x01, 0x95,0x01, 0x81,0x02,
    0x75,0x06, 0x95,0x01, 0x81,0x03,
    0x05,0x01, 0x09,0x30, 0x16,0x00,0x00, 0x26,0x10,0x27, 0x75,0x10, 0x95,0x01, 0x81,0x02,
    0x09,0x31, 0x16,0x00,0x00, 0x26,0x10,0x27, 0x75,0x10, 0x95,0x01, 0x81,0x02,
])

def build_touch_desc():
    head = bytes([0x05,0x0D, 0x09,0x04, 0xA1,0x01, 0x85,0x02])
    tail = bytes([0x05,0x0D, 0x09,0x54, 0x15,0x00, 0x25,0x05, 0x75,0x08, 0x95,0x01, 0x81,0x02, 0xC0])
    return head + TOUCH_CONTACT_ITEMS * TOUCH_CONTACTS + tail

TOUCH_DESC = build_touch_desc()

def zero_touch():
    out = bytearray(TOUCH_LEN)
    for slot in range(TOUCH_CONTACTS):
        out[slot * 6] = slot
    return bytes(out)

def _pad_ascii(s, length):
    b = s.encode("utf-8")[:length - 1]
    return b + b"\x00" * (length - len(b))

def _pad_event(payload):
    return payload + b"\x00" * (UHID_EVENT_SIZE - len(payload))

def build_create2(name="Efootball Wi-Fi Controller", desc=DESC):
    header = struct.pack(
        "<I128s64s64sHHIIII",
        UHID_CREATE2,
        _pad_ascii(name, 128),
        _pad_ascii("wifi", 64),
        _pad_ascii("efootball-wifi-1", 64),
        len(desc),
        BUS_BLUETOOTH,
        0x1234,
        0x5678,
        1,
        0,
    )
    return _pad_event(header + desc)

def build_input2(report, report_id=1):
    return _pad_event(struct.pack("<IHB", UHID_INPUT2, len(report) + 1, report_id) + report)

def build_get_report_reply(req_id, rnum, rtype, report, report_id=1):
    if rtype == UHID_INPUT_REPORT and rnum in (0, report_id):
        return _pad_event(struct.pack("<IIHHB", UHID_GET_REPORT_REPLY, req_id, 0, len(report) + 1, report_id) + report)
    return _pad_event(struct.pack("<IIHH", UHID_GET_REPORT_REPLY, req_id, 5, 0))

def build_set_report_reply(req_id, err=0):
    return _pad_event(struct.pack("<IIH", UHID_SET_REPORT_REPLY, req_id, err))

def build_destroy():
    return _pad_event(struct.pack("<I", UHID_DESTROY))

def seq_newer(seq, last_seq):
    diff = (seq - last_seq) & 0xFFFF
    return 0 < diff < 0x8000

def main():
    port = int(sys.argv[1]) if len(sys.argv) >= 2 else 4242
    name = sys.argv[2] if len(sys.argv) >= 3 else (socket.gethostname() or "Googlebook")
    pong = ("EFPONG:" + name).encode("utf-8")

    if not os.path.exists("/dev/uhid"):
        print("Error: /dev/uhid not found", file=sys.stderr)
        sys.exit(2)

    fd = os.open("/dev/uhid", os.O_RDWR | os.O_NONBLOCK)
    fd_touch = os.open("/dev/uhid", os.O_RDWR | os.O_NONBLOCK)
    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    sock.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
    sock.bind(("0.0.0.0", port))

    running = True
    def stop(_sig, _frame):
        nonlocal running
        running = False
    signal.signal(signal.SIGINT, stop)
    signal.signal(signal.SIGTERM, stop)

    last_report = b"\x00" * 8
    last_touch = zero_touch()
    last_sender = None
    last_seq = -1
    last_rx = 0.0
    connected = False

    def write_uhid(ev, which=fd):
        os.write(which, ev)

    def send_report(rep):
        nonlocal last_report
        if rep != last_report:
            last_report = rep
            write_uhid(build_input2(rep), fd)

    def send_touch_report(rep):
        nonlocal last_touch
        if rep != last_touch:
            last_touch = rep
            write_uhid(build_input2(rep, 2), fd_touch)

    def handle_uhid(which, is_touch):
        try:
            ev = os.read(which, UHID_EVENT_SIZE)
            if len(ev) >= 4:
                etype = struct.unpack_from("<I", ev, 0)[0]
                if etype == UHID_GET_REPORT and len(ev) >= 10:
                    req_id, rnum, rtype = struct.unpack_from("<IBB", ev, 4)
                    if is_touch:
                        write_uhid(build_get_report_reply(req_id, rnum, rtype, last_touch, 2), which)
                    else:
                        write_uhid(build_get_report_reply(req_id, rnum, rtype, last_report), which)
                elif etype == UHID_SET_REPORT and len(ev) >= 8:
                    req_id = struct.unpack_from("<I", ev, 4)[0]
                    write_uhid(build_set_report_reply(req_id, 0), which)
        except BlockingIOError:
            pass

    try:
        write_uhid(build_create2(), fd)
        write_uhid(build_create2("Efootball Wi-Fi Touchscreen", TOUCH_DESC), fd_touch)
        print(f"Listening on UDP 0.0.0.0:{port} as '{name}' (keyboard + touchscreen, Ctrl+C to stop)", flush=True)
        while running:
            rlist, _, _ = select.select([sock, fd, fd_touch], [], [], 0.5)
            now = time.monotonic()
            if fd in rlist:
                handle_uhid(fd, False)
            if fd_touch in rlist:
                handle_uhid(fd_touch, True)
            if sock in rlist:
                data, addr = sock.recvfrom(256)
                if data == b"EFPING":
                    sock.sendto(pong, addr)
                elif len(data) == 12 and data[0] == 0xEF and data[1] == 0x01:
                    seq = (data[2] << 8) | data[3]
                    sender = addr[0]
                    if sender == last_sender and now - last_rx < 2.0 and not seq_newer(seq, last_seq):
                        continue
                    last_sender, last_seq, last_rx = sender, seq, now
                    send_report(data[4:12])
                    if not connected:
                        connected = True
                        print(f"Connected: {sender}", flush=True)
                elif len(data) == 4 + TOUCH_LEN and data[0] == 0xEF and data[1] == 0x02:
                    seq = (data[2] << 8) | data[3]
                    sender = addr[0]
                    if sender == last_sender and now - last_rx < 2.0 and not seq_newer(seq, last_seq):
                        continue
                    last_sender, last_seq, last_rx = sender, seq, now
                    send_touch_report(data[4:4 + TOUCH_LEN])
                    if not connected:
                        connected = True
                        print(f"Connected (touch): {sender}", flush=True)
            if connected and now - last_rx > DEAD_SEC:
                send_report(b"\x00" * 8)
                send_touch_report(zero_touch())
                connected = False
                last_sender = None
                print("Controller idle; keys and touches released", flush=True)
    finally:
        try:
            send_report(b"\x00" * 8)
            send_touch_report(zero_touch())
            write_uhid(build_destroy(), fd)
            write_uhid(build_destroy(), fd_touch)
        except OSError:
            pass
        sock.close()
        os.close(fd)
        os.close(fd_touch)
        print("Stopped", flush=True)

if __name__ == "__main__":
    main()
