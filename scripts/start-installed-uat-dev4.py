# SPDX-License-Identifier: AGPL-3.0-or-later
"""Launch the admitted HM-06.P1 package without repository build inputs."""

import hashlib
from pathlib import Path
import subprocess
import sys

PACKAGE_SHA = "5F89DCCBE7C3216A557E8CD7DA8F348DBF11383A768C698DF5FC690CF956FBE8"
MANIFEST_SHA = "F056C07B04D9A81B3996B8116ED5D4605F4D1484B1307960F90B12893214A434"


def main():
    package = Path(__file__).resolve().parent / PACKAGE_SHA
    manifest = package / "package.json"
    if not manifest.is_file() or manifest.is_symlink():
        raise ValueError("Installed HM-06.P1 package manifest is missing or redirected")
    with manifest.open("rb") as source:
        actual = hashlib.file_digest(source, "sha256").hexdigest().upper()
    if actual != MANIFEST_SHA:
        raise ValueError("Installed HM-06.P1 package manifest identity differs from the admitted version")
    return subprocess.call([sys.executable, str(package / "launch-uat.py"), *sys.argv[1:]])


if __name__ == "__main__":
    try:
        sys.exit(main())
    except (OSError, ValueError) as error:
        print(f"Installed UAT launch failed: {error}", file=sys.stderr)
        sys.exit(2)
