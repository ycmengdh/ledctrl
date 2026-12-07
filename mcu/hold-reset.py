"""Arm a Cortex-M reset catch using ST-LINK/V2, then hand off to OpenOCD."""

from collections import Counter
import ctypes as ct
import struct
import sys
import time


STLINK_OK = 0x80
DHCSR = 0xE000EDF0
DEMCR = 0xE000EDFC
DEBUG_HALT = 0xA05F0003
RESET_CATCH = 1
S_HALT = 1 << 17
S_RESET_ST = 1 << 25


class Probe:
    def __init__(self, dll):
        self.usb = ct.CDLL(dll)
        signatures = {
            "libusb_init": ([ct.POINTER(ct.c_void_p)], ct.c_int),
            "libusb_open_device_with_vid_pid": (
                [ct.c_void_p, ct.c_uint16, ct.c_uint16], ct.c_void_p
            ),
            "libusb_claim_interface": ([ct.c_void_p, ct.c_int], ct.c_int),
            "libusb_release_interface": ([ct.c_void_p, ct.c_int], ct.c_int),
            "libusb_bulk_transfer": (
                [ct.c_void_p, ct.c_ubyte, ct.c_void_p, ct.c_int,
                 ct.POINTER(ct.c_int), ct.c_uint], ct.c_int
            ),
            "libusb_close": ([ct.c_void_p], None),
            "libusb_exit": ([ct.c_void_p], None),
        }
        for name, (arguments, result) in signatures.items():
            function = getattr(self.usb, name)
            function.argtypes = arguments
            function.restype = result

    def __enter__(self):
        self.context = ct.c_void_p()
        if self.usb.libusb_init(ct.byref(self.context)) != 0:
            raise OSError("Unable to initialize USB")
        self.handle = self.usb.libusb_open_device_with_vid_pid(self.context, 0x0483, 0x3748)
        if self.handle and self.usb.libusb_claim_interface(self.handle, 0) == 0:
            return self
        if self.handle:
            self.usb.libusb_close(self.handle)
        self.usb.libusb_exit(self.context)
        raise OSError("Unable to claim ST-LINK/V2. Close other tools using the probe.")

    def __exit__(self, *_):
        self.usb.libusb_release_interface(self.handle, 0)
        self.usb.libusb_close(self.handle)
        self.usb.libusb_exit(self.context)

    def transfer(self, endpoint, data):
        count = ct.c_int()
        result = self.usb.libusb_bulk_transfer(
            self.handle, endpoint, data, len(data), ct.byref(count), 200
        )
        if result or count.value != len(data):
            raise OSError(f"ST-LINK USB transfer failed ({result}, {count.value} bytes)")
        return data.raw

    def command(self, payload, response_size=2):
        self.transfer(0x02, ct.create_string_buffer(payload, 16))
        if response_size:
            return self.transfer(0x81, ct.create_string_buffer(response_size))
        return b""

    def write_debug(self, address, value):
        return self.command(b"\xf2\x35" + struct.pack("<II", address, value))[0]

    def read_debug(self, address):
        response = self.command(b"\xf2\x36" + struct.pack("<I", address), 8)
        return response[0], struct.unpack_from("<I", response, 4)[0]


def catch_reset(probe, timeout):
    if probe.command(b"\xf5")[0] == 2:
        probe.command(b"\xf2\x21", 0)  # Leave debug mode before entering SWD.
    probe.command(b"\xf2\x43\x03\x00")  # SWD speed of 950 kHz.

    print("READY - Press and HOLD the board RESET button. Wait for RELEASE RESET NOW.")
    deadline = time.monotonic() + timeout
    next_update = time.monotonic() + 5
    statuses = Counter()
    armed = False
    while time.monotonic() < deadline:
        if not armed:
            entered = probe.command(b"\xf2\x30\xa3")[0]  # Enter SWD without toggling NRST.
            if entered == STLINK_OK:
                stopped = probe.write_debug(DHCSR, DEBUG_HALT)
                catch = probe.write_debug(DEMCR, RESET_CATCH)
                statuses[f"DHCSR={stopped:#04x} DEMCR={catch:#04x}"] += 1
                if stopped == STLINK_OK and catch == STLINK_OK:
                    armed = True
                    print("RELEASE RESET NOW - Reset catch is armed.")
            else:
                statuses[f"SWD entry={entered:#04x}"] += 1
        if armed:
            status, dhcsr = probe.read_debug(DHCSR)
            if status == STLINK_OK and dhcsr & S_HALT and not dhcsr & S_RESET_ST:
                print(f"HALTED - DHCSR={dhcsr:#010x}")
                return True
            statuses[f"DHCSR read={status:#04x} value={dhcsr:#010x}"] += 1
            probe.write_debug(DHCSR, DEBUG_HALT)
        if time.monotonic() >= next_update:
            print(f"Waiting with RESET {'released' if armed else 'held'} ({dict(statuses)})")
            next_update += 5
        time.sleep(0.005)

    print(f"TIMEOUT - Release RESET. Probe results: {dict(statuses)}")
    return False


if __name__ == "__main__":
    try:
        with Probe(sys.argv[1]) as probe:
            success = catch_reset(probe, int(sys.argv[2]))
    except OSError as error:
        print(error)
        success = False
    raise SystemExit(0 if success else 1)
