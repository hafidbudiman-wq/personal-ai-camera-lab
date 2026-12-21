"""Entry point: python -m camlab [--check] [--verbose] [--no-tailscale]"""

import argparse
import logging
import signal
import sys
import threading

from . import config as cfg
from . import netdetect
from .server import App, setup_logging


def main(argv=None):
    p = argparse.ArgumentParser(prog="camlab", description="Personal AI Camera Lab V0.1 server")
    p.add_argument("--check", action="store_true", help="cek konfigurasi lalu keluar")
    p.add_argument("--verbose", action="store_true", help="log detail tiap request")
    p.add_argument("--no-tailscale", action="store_true", help="hanya 127.0.0.1 (uji lokal)")
    args = p.parse_args(argv)

    try:
        conf = cfg.load()
        if conf.tailscale_ip:
            netdetect.check_bind_address(conf.tailscale_ip)
    except (cfg.ConfigError, ValueError) as exc:
        print(f"KONFIGURASI SALAH: {exc}", file=sys.stderr)
        return 2

    if args.check:
        ts = conf.tailscale_ip or netdetect.detect_tailscale_ip() or "(belum terdeteksi)"
        print(f"OK. port={conf.port} device={conf.device_name} tailscale={ts} logs={conf.log_dir}")
        return 0

    setup_logging(conf.log_dir, args.verbose)
    app = App(conf)
    try:
        app.start(with_tailscale=not args.no_tailscale)
    except OSError as exc:
        logging.getLogger("camlab").error("Gagal start di port %s: %s (server lain sudah jalan?)",
                                          conf.port, exc)
        return 1

    done = threading.Event()
    for sig in (signal.SIGINT, signal.SIGTERM):
        signal.signal(sig, lambda *_: done.set())
    done.wait()
    app.stop()
    return 0


if __name__ == "__main__":
    sys.exit(main())
