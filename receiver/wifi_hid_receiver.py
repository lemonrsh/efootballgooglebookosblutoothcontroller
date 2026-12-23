#!/usr/bin/env python3
"""
Same-network UDP -> /dev/uhid virtual keyboard receiver for Efootball Google book controller.
Zero external dependencies; requires root access to /dev/uhid (KernelSU/su on Android, sudo on Linux/ChromeOS Dev Mode).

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

def _pad_ascii(s, length):
    b = s.encode("utf-8")[:length - 1]
    return b + b"\x00" * (length - len(b))

def _pad_event(payload):
    return payload + b"\x00" * (UHID_EVENT_SIZE - len(payload))

def build_create2(name="Efootball Wi-Fi Controller"):
    header = struct.pack(
        "<I128s64s64sHHIIII",
        UHID_CREATE2,
        _pad_ascii(name, 128),
        _pad_ascii("wifi", 64),
        _pad_ascii("efootball-wifi-1", 64),
        len(DESC),
        BUS_BLUETOOTH,
        0x1234,
        0x5678,
        1,
        0,
    )
    return _pad_event(header + DESC)

def build_input2(report8):
    return _pad_event(struct.pack("<IHB", UHID_INPUT2, 9, 1) + report8)

def build_get_report_reply(req_id, rnum, rtype, report8):
    if rtype == UHID_INPUT_REPORT and rnum in (0, 1):
        return _pad_event(struct.pack("<IIHHB", UHID_GET_REPORT_REPLY, req_id, 0, 9, 1) + report8)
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
    last_sender = None
    last_seq = -1
    last_rx = 0.0
    connected = False

    def write_uhid(ev):
        os.write(fd, ev)

    def send_report(rep):
        nonlocal last_report
        if rep != last_report:
            last_report = rep
            write_uhid(build_input2(rep))

    try:
        write_uhid(build_create2())
        print(f"Listening on UDP 0.0.0.0:{port} as '{name}' (Ctrl+C to stop)", flush=True)
        while running:
            rlist, _, _ = select.select([sock, fd], [], [], 0.5)
            now = time.monotonic()
            if fd in rlist:
                try:
                    ev = os.read(fd, UHID_EVENT_SIZE)
                    if len(ev) >= 4:
                        etype = struct.unpack_from("<I", ev, 0)[0]
                        if etype == UHID_GET_REPORT and len(ev) >= 10:
                            req_id, rnum, rtype = struct.unpack_from("<IBB", ev, 4)
                            write_uhid(build_get_report_reply(req_id, rnum, rtype, last_report))
                        elif etype == UHID_SET_REPORT and len(ev) >= 8:
                            req_id = struct.unpack_from("<I", ev, 4)[0]
                            write_uhid(build_set_report_reply(req_id, 0))
                except BlockingIOError:
                    pass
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
            if connected and now - last_rx > DEAD_SEC:
                send_report(b"\x00" * 8)
                connected = False
                last_sender = None
                print("Controller idle; keys released", flush=True)
    finally:
        try:
            send_report(b"\x00" * 8)
            write_uhid(build_destroy())
        except OSError:
            pass
        sock.close()
        os.close(fd)
        print("Stopped", flush=True)

if __name__ == "__main__":
    main()
