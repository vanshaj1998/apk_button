#!/usr/bin/env python3
"""VolumeMouse PC relay client. The pairing token stays in a local config file."""

import argparse
import asyncio
import json
import re
import secrets
import sys
from pathlib import Path
from urllib.parse import urlparse

import pyautogui
import qrcode
from websockets.asyncio.client import connect
from websockets.exceptions import ConnectionClosed

CONFIG_DIR = Path.home() / ".volumouse"
CONFIG_FILE = CONFIG_DIR / "config.json"
VALID_ACTIONS = {"left_click", "right_click", "middle_click", "double_click"}
MAX_BACKOFF_SECONDS = 60


def new_token():
    return secrets.token_urlsafe(32)


def validate_relay_url(url):
    parsed = urlparse(url)
    if (parsed.scheme != "wss" or not parsed.hostname or parsed.path not in ("", "/")
            or parsed.query or parsed.fragment or parsed.username or parsed.password):
        raise ValueError("Relay URL must be a secure WebSocket URL, e.g. wss://relay.example.com")
    try:
        parsed.port
    except ValueError as error:
        raise ValueError("Relay URL contains an invalid port") from error
    return f"wss://{parsed.netloc}/ws"


def load_config(relay_url, regenerate):
    CONFIG_DIR.mkdir(parents=True, exist_ok=True)
    config = {}
    created_pairing = regenerate or not CONFIG_FILE.exists()
    if CONFIG_FILE.exists() and not regenerate:
        try:
            config = json.loads(CONFIG_FILE.read_text(encoding="utf-8"))
        except (OSError, json.JSONDecodeError) as error:
            raise RuntimeError(f"Cannot read {CONFIG_FILE}: {error}") from error
        if not isinstance(config, dict):
            raise RuntimeError(f"Invalid pairing config in {CONFIG_FILE}: expected a JSON object")

    url = relay_url or config.get("relay_url")
    if not url:
        url = input("Relay URL (e.g. wss://relay.example.com): ").strip()
    if not isinstance(url, str):
        raise RuntimeError(f"Invalid relay URL in {CONFIG_FILE}")
    endpoint = validate_relay_url(url)

    token = config.get("token") if not regenerate else None
    if not isinstance(token, str) or not re.fullmatch(r"[A-Za-z0-9_-]{43}", token):
        token = new_token()
        created_pairing = True
    config = {"relay_url": url.rstrip("/"), "token": token}
    CONFIG_FILE.write_text(json.dumps(config, indent=2) + "\n", encoding="utf-8")
    try:
        CONFIG_FILE.chmod(0o600)
    except OSError:
        pass
    return config, endpoint, created_pairing


def print_pairing(config):
    pair_data = json.dumps({
        "relay_url": config["relay_url"],
        "token": config["token"],
    }, separators=(",", ":"))
    print("\n--- VolumeMouse pairing ---")
    print(f"Relay: {config['relay_url']}")
    print(f"Pairing secret: {config['token']}")
    print(f"Android app pairing field: paste the pairing secret above")
    print(f"Pairing QR data: {pair_data}")
    qr = qrcode.QRCode(border=1)
    qr.add_data(pair_data)
    qr.make(fit=True)
    qr.print_ascii(invert=True)
    print(f"Config: {CONFIG_FILE}")
    print("---------------------------\n")


def perform_click(message):
    action = message.get("action")
    if action not in VALID_ACTIONS:
        return
    try:
        if action == "double_click":
            button = message.get("button", "left")
            if button not in {"left", "right", "middle"}:
                return
            pyautogui.doubleClick(button=button, interval=0.08)
        else:
            pyautogui.click(button=action.removesuffix("_click"))
    except pyautogui.FailSafeException:
        print("\nKill switch activated: cursor reached the upper-left corner. Exiting.")
        raise


async def run_client(config, endpoint, require_confirmation):
    backoff = 1
    approved = not require_confirmation
    pyautogui.FAILSAFE = True
    pyautogui.PAUSE = 0
    print("Mouse kill switch: move the cursor to the upper-left corner or press Ctrl+C.")

    while True:
        try:
            async with connect(
                endpoint,
                ping_interval=20,
                ping_timeout=20,
                close_timeout=5,
                max_size=1024,
            ) as websocket:
                await websocket.send(json.dumps({
                    "type": "auth",
                    "role": "pc",
                    "token": config["token"],
                }))
                auth = json.loads(await asyncio.wait_for(websocket.recv(), timeout=8))
                if auth.get("type") != "authenticated" or auth.get("role") != "pc":
                    raise RuntimeError("Relay did not authenticate this PC client")
                backoff = 1
                approved = not require_confirmation
                print("Connected to relay; waiting for phone.")

                async for raw_message in websocket:
                    try:
                        message = json.loads(raw_message)
                    except json.JSONDecodeError:
                        continue
                    if message.get("type") == "pc_status":
                        if message.get("online") is False:
                            print("PC presence update: offline.")
                        continue
                    if message.get("type") == "phone_status":
                        if message.get("online") is True and require_confirmation and not approved:
                            print("A phone connected. Confirm it can control this computer? [y/N] ")
                            answer = await asyncio.to_thread(input)
                            approved = answer.strip().lower() in {"y", "yes"}
                            print("Phone commands enabled." if approved else "Phone rejected.")
                        elif message.get("online") is False:
                            approved = not require_confirmation
                            print("Phone disconnected.")
                        elif message.get("online") is True:
                            print("Phone connected.")
                        continue

                    if message.get("action") in VALID_ACTIONS and approved:
                        perform_click(message)

        except KeyboardInterrupt:
            print("\nDisconnected by user.")
            return
        except pyautogui.FailSafeException:
            return
        except (ConnectionClosed, OSError, asyncio.TimeoutError, RuntimeError, ValueError) as error:
            print(f"Relay connection ended: {error}")

        delay = min(backoff, MAX_BACKOFF_SECONDS)
        print(f"Reconnecting in {delay}s...")
        await asyncio.sleep(delay)
        backoff = min(backoff * 2, MAX_BACKOFF_SECONDS)


def main():
    parser = argparse.ArgumentParser(description="Use phone volume buttons as remote mouse clicks.")
    parser.add_argument("--relay", help="Relay URL (wss://...)")
    parser.add_argument(
        "--regenerate-pairing",
        action="store_true",
        help="Create a new pairing secret, invalidating the previous secret.",
    )
    parser.add_argument(
        "--confirm-pairing",
        action="store_true",
        help="Ask for local approval whenever a phone connects.",
    )
    args = parser.parse_args()

    try:
        config, endpoint, created_pairing = load_config(args.relay, args.regenerate_pairing)
        if created_pairing:
            print_pairing(config)
        else:
            print(f"Using the existing pairing secret from {CONFIG_FILE}.")
        asyncio.run(run_client(config, endpoint, args.confirm_pairing))
    except (OSError, RuntimeError, ValueError) as error:
        print(f"VolumeMouse: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
