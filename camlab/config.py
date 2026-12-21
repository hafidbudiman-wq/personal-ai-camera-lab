"""Load configuration from config/camera-lab.env, config/secret.env and the environment.

Nothing secret is hardcoded. The access token lives only in config/secret.env
(created by install.sh, chmod 600, ignored by git) or in the CAMLAB_TOKEN env var.
"""

import os
import socket
from dataclasses import dataclass
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
CONFIG_DIR = ROOT / "config"
CONFIG_FILE = CONFIG_DIR / "camera-lab.env"
SECRET_FILE = CONFIG_DIR / "secret.env"
MIN_TOKEN_LEN = 24


class ConfigError(Exception):
    pass


def parse_env_file(path):
    values = {}
    if not path.exists():
        return values
    for raw in path.read_text(encoding="utf-8").splitlines():
        line = raw.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key, _, value = line.partition("=")
        value = value.strip()
        if len(value) >= 2 and value[0] == value[-1] and value[0] in "\"'":
            value = value[1:-1]
        values[key.strip()] = value
    return values


@dataclass
class Config:
    token: str
    port: int = 8080
    tailscale_ip: str = ""
    device_name: str = "hp-kamera"
    metrics_interval: int = 10
    gap_seconds: float = 3.0
    max_frame_bytes: int = 3_000_000
    log_dir: Path = ROOT / "logs"


def load(env=None):
    env = os.environ if env is None else env
    merged = {}
    merged.update(parse_env_file(CONFIG_FILE))
    merged.update(parse_env_file(SECRET_FILE))
    merged.update({k: v for k, v in env.items() if k.startswith("CAMLAB_")})

    token = merged.get("CAMLAB_TOKEN", "")
    if len(token) < MIN_TOKEN_LEN:
        raise ConfigError(
            "Token akses belum ada / terlalu pendek. Jalankan: bash install.sh "
            "(atau bash bin/rotate-token.sh)"
        )

    def as_int(key, default):
        try:
            return int(merged.get(key) or default)
        except ValueError:
            raise ConfigError(f"{key} harus angka")

    def as_float(key, default):
        try:
            return float(merged.get(key) or default)
        except ValueError:
            raise ConfigError(f"{key} harus angka")

    log_dir = Path(merged.get("CAMLAB_LOG_DIR") or (ROOT / "logs"))
    return Config(
        token=token,
        port=as_int("CAMLAB_PORT", 8080),
        tailscale_ip=(merged.get("CAMLAB_TAILSCALE_IP") or "").strip(),
        device_name=merged.get("CAMLAB_DEVICE_NAME") or socket.gethostname(),
        metrics_interval=max(2, as_int("CAMLAB_METRICS_INTERVAL", 10)),
        gap_seconds=max(1.0, as_float("CAMLAB_GAP_SECONDS", 3.0)),
        max_frame_bytes=as_int("CAMLAB_MAX_FRAME_BYTES", 3_000_000),
        log_dir=log_dir,
    )
