#!/usr/bin/env python3
"""Remove local demo credentials and data. Dry run by default; pass --apply to delete.

Removes (all git-ignored):
  * .env, backend/.env, backend/.env.test
  * backend/data/ (demo accounts, wallets, rides)
  * provider settings in local.properties (sdk.dir and all other lines are kept)
  * app/build/, core/build/ and driver/build/ (APKs may contain the old public configuration)

It does not delete a Firebase service account key stored elsewhere, and cannot revoke keys: also delete or rotate them in each provider's dashboard. Configuration
templates are never touched. Stop the backend and Android Studio builds first.
"""
import os
import shutil
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
TARGETS = [".env", "backend/.env", "backend/.env.test", "backend/data", "app/build", "core/build", "driver/build"]
KEYS = {"BACKEND_BASE_URL", "PAYMENT_PROVIDER", "PAYMENT_PUBLIC_KEY", "MAPS_API_KEY", "PLACES_API_KEY",
        "ROUTING_API_KEY", "AUTH_PROVIDER", "DEV_BACKEND_BASE_URL", "MAP_PROVIDER", "MAP_STYLE_URL", "FIREBASE_APP_ID",
        "DRIVER_FIREBASE_APP_ID", "FIREBASE_API_KEY", "FIREBASE_PROJECT_ID", "FIREBASE_SENDER_ID"}


def clean_properties(text):
    """Returns (remaining text, removed key names)."""
    kept, removed = [], []
    for line in text.splitlines(keepends=True):
        key = line.split("=", 1)[0].strip()
        if "=" in line and key in KEYS:
            removed.append(key)
        else:
            kept.append(line)
    return "".join(kept), removed


def main(argv):
    if any(a != "--apply" for a in argv):
        print(__doc__)
        return 2
    apply = bool(argv)
    verb = "Removed" if apply else "Would remove"
    for rel in TARGETS:
        path = os.path.join(ROOT, *rel.split("/"))
        if not os.path.lexists(path):
            continue
        if apply:
            if os.path.isdir(path) and not os.path.islink(path):
                shutil.rmtree(path)
            else:
                os.remove(path)
        print(f"{verb}: {rel}")
    props = os.path.join(ROOT, "local.properties")
    if os.path.exists(props):
        with open(props, encoding="utf-8", newline="") as fh:
            remaining, removed = clean_properties(fh.read())
        if removed:
            if apply:
                with open(props, "w", encoding="utf-8", newline="") as fh:
                    fh.write(remaining)
            print(f"{verb} from local.properties: {', '.join(removed)}")
    if not apply:
        print("Dry run: nothing was changed. Run again with --apply to delete.")
    print("Remember to revoke the keys in each provider's dashboard.")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
