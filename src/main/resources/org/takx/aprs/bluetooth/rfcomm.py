"""Bridge a Linux RFCOMM socket to binary stdio. The first stdout byte signals readiness."""
import os
import select
import socket
import sys


def bridge(address, channel, timeout):
    with socket.socket(socket.AF_BLUETOOTH, socket.SOCK_STREAM, socket.BTPROTO_RFCOMM) as radio:
        radio.settimeout(timeout)
        radio.connect((address, channel))
        radio.settimeout(None)
        output = sys.stdout.buffer
        output.write(b"\x00")
        output.flush()
        while True:
            readable, _, _ = select.select([0, radio], [], [])
            if radio in readable:
                data = radio.recv(4096)
                if not data:
                    return
                output.write(data)
                output.flush()
            if 0 in readable:
                data = os.read(0, 4096)
                if not data:
                    return
                radio.sendall(data)


if __name__ == "__main__":
    try:
        bridge(sys.argv[1], int(sys.argv[2]), int(sys.argv[3]) / 1000)
    except (OSError, AttributeError) as error:
        print(str(error)[:500], file=sys.stderr)
        sys.exit(1)
