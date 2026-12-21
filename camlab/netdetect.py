"""Bind-address safety and Tailscale IP detection.

Rules (Engineering Baseline V1.1):
  * the server binds only to 127.0.0.1 and to this phone's Tailscale IP;
  * never 0.0.0.0, never a Wi-Fi/LAN/carrier address.

Carrier networks (Telkomsel 4G included) may hand out CGNAT addresses that are
ALSO in 100.64.0.0/10, so "IP starts with 100." is not proof of Tailscale.
Auto-detection therefore also checks that Tailscale's own resolver at
100.100.100.100 answers a DNS query, which only happens through the tailnet.

Run `python -m camlab.netdetect` to print the detected Tailscale IP.
"""

import ipaddress
import os
import socket
import struct
import sys

TAILSCALE_NET = ipaddress.ip_network("100.64.0.0/10")
QUAD100 = "100.100.100.100"
LOOPBACK = "127.0.0.1"


def is_tailscale_range(ip):
    try:
        addr = ipaddress.ip_address(ip)
    except ValueError:
        return False
    return addr.version == 4 and addr in TAILSCALE_NET and ip != QUAD100


def check_bind_address(ip):
    """Raise ValueError unless ip is loopback or inside the Tailscale range."""
    try:
        addr = ipaddress.ip_address(ip)
    except ValueError:
        raise ValueError(f"Alamat bind tidak valid: {ip!r}")
    if addr.is_unspecified:
        raise ValueError("Bind ke 0.0.0.0 / :: DILARANG (tidak boleh expose ke semua jaringan)")
    if addr.is_loopback or is_tailscale_range(ip):
        return ip
    raise ValueError(
        f"Bind ke {ip} DILARANG: hanya 127.0.0.1 dan IP Tailscale (100.64.0.0/10) yang diizinkan"
    )


def _route_source_ip(dest=QUAD100):
    """Local source IP the kernel would use to reach dest (no packet is sent)."""
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        s.connect((dest, 53))
        return s.getsockname()[0]
    except OSError:
        return None
    finally:
        s.close()


def quad100_answers(timeout=1.5):
    """True if Tailscale's resolver 100.100.100.100 answers a DNS query."""
    query_id = int.from_bytes(os.urandom(2), "big")
    header = struct.pack(">HHHHHH", query_id, 0x0100, 1, 0, 0, 0)
    qname = b"".join(bytes([len(p)]) + p for p in (b"tailscale", b"com")) + b"\x00"
    packet = header + qname + struct.pack(">HH", 1, 1)
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    s.settimeout(timeout)
    try:
        s.sendto(packet, (QUAD100, 53))
        data, _ = s.recvfrom(512)
        return len(data) >= 2 and int.from_bytes(data[:2], "big") == query_id
    except OSError:
        return False
    finally:
        s.close()


def detect_tailscale_ip():
    ip = _route_source_ip()
    if ip and is_tailscale_range(ip) and quad100_answers():
        return ip
    return None


def main():
    ip = detect_tailscale_ip()
    if ip:
        print(ip)
        return 0
    print("", end="")
    sys.stderr.write(
        "Tailscale IP tidak terdeteksi. Pastikan aplikasi Tailscale aktif (Connected) "
        "dan Termux tidak dikecualikan dari VPN.\n"
    )
    return 1


if __name__ == "__main__":
    sys.exit(main())
