"""Entry point: `python -m treadpod_pod`."""

from __future__ import annotations

import argparse
import asyncio
import logging

from . import protocol
from .pod import Pod


def main() -> None:
    parser = argparse.ArgumentParser(description="TreadPod footpod: relays treadmill speed from the phone to the watch.")
    parser.add_argument("--name", default="TreadPod", help="Bluetooth name (default TreadPod)")
    parser.add_argument("--adapter", help="BlueZ adapter, for example hci0 (Linux only)")
    parser.add_argument("--mph", type=float, default=0.0, help="starting speed, for testing without the phone")
    parser.add_argument("--incline", type=float, default=0.0, help="starting incline in percent, for testing")
    parser.add_argument("--treadmill", action="store_true",
                        help="also offer the Fitness Machine treadmill service, so the watch can read incline")
    parser.add_argument("-v", "--verbose", action="store_true", help="log Bluetooth details")
    args = parser.parse_args()

    logging.basicConfig(
        level=logging.DEBUG if args.verbose else logging.INFO,
        format="%(asctime)s %(levelname)s %(name)s: %(message)s",
    )
    if not args.verbose:
        logging.getLogger("bless").setLevel(logging.WARNING)

    # Imported here so `--help` works without bless installed.
    from .server import PodServer

    pod = Pod()
    pod.apply(protocol.SetSpeed(args.mph * protocol.METERS_PER_SECOND_PER_MPH))
    pod.apply(protocol.SetIncline(args.incline))
    try:
        asyncio.run(PodServer(pod, name=args.name, adapter=args.adapter, treadmill=args.treadmill).run())
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
