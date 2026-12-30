#!/usr/bin/env python3
"""Configure persistent MeetingScribe test signing in GitHub Actions."""
import base64
import getpass
import os
from pathlib import Path
import subprocess
import sys

REPO = "eabbasiyan-maker/Meeting-Script-"

def main():
    if len(sys.argv) != 2:
        sys.exit("Usage: python3 configure_signing.py MeetingScribe-TestSigning.p12")
    key = Path(sys.argv[1]).read_bytes()
    subprocess.run(["gh", "auth", "status"], check=True)
    password = getpass.getpass("PKCS12 password: ")
    env = dict(os.environ, MS_SIGN_PASS=password)
    subprocess.run(["keytool", "-list", "-storetype", "PKCS12", "-keystore",
                    sys.argv[1], "-alias", "meetingscribe", "-storepass:env", "MS_SIGN_PASS"],
                   env=env, stdout=subprocess.DEVNULL, check=True)
    values = {"MEETINGSCRIBE_KEYSTORE_B64": base64.b64encode(key).decode("ascii"),
              "MEETINGSCRIBE_KEYSTORE_PASSWORD": password, "MEETINGSCRIBE_KEY_ALIAS": "meetingscribe",
              "MEETINGSCRIBE_KEY_PASSWORD": password}
    for name, value in values.items():
        subprocess.run(["gh", "secret", "set", name, "--repo", REPO],
                       input=value, text=True, stdout=subprocess.DEVNULL, check=True)
        print("Configured", name)
    print("Signing secrets configured. Re-run the APK workflow.")

if __name__ == "__main__":
    main()
