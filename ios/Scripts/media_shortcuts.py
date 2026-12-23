#!/usr/bin/env python3
"""Verify the bundled shortcuts on macOS, or regenerate them with --sign.

Signing submits the three fixed workflows to Apple in "anyone" mode.
https://support.apple.com/guide/shortcuts-mac/apdf01f8c054/mac
No access to the user's Shortcuts library, no import and no playback.
"""

import argparse
import plistlib
from pathlib import Path
import re
import subprocess
from tempfile import TemporaryDirectory


DESTINATION = Path(__file__).resolve().parents[1] / "App" / "MediaShortcuts"
# https://www.shortcutactions.com/actions/playpause
# https://www.shortcutactions.com/actions/skip-forward
# https://docs.scpl.dev/actions/skipback (default is the start of this song)
COMMANDS = {
    "Play": ("pausemusic", {"WFPlayPauseBehavior": "Play/Pause"}),
    "Next": ("skipforward", {}),
    "Back": ("skipback", {"WFSkipBackBehavior": "Previous Song"}),
}


def run(tool, *args):
    return subprocess.check_output(["/usr/bin/" + tool, *args])


def verify(path, actions):
    # Check the Apple certificate chain locally. The leaf supplies the public
    # key used by Apple's archive utility to verify the signed container.
    blob = path.read_bytes()
    if blob[:8] != b"AEA1\0\0\0\0" or len(blob) > 256_000:
        raise ValueError(f"{path.name}: expected a signed shortcut")
    header = plistlib.loads(blob[12 : 12 + int.from_bytes(blob[8:12], "little")])
    if header.keys() != {"SigningCertificateChain"}:
        raise ValueError(f"{path.name}: unexpected signing metadata")
    with TemporaryDirectory() as work:
        root = Path(work)
        leaf, intermediate, anchor = [root / f"{i}.der" for i in range(3)]
        chain = header["SigningCertificateChain"]
        if len(chain) != 3:
            raise ValueError(f"{path.name}: unexpected certificate chain")
        for item, cert in zip([leaf, intermediate, anchor], chain):
            item.write_bytes(cert)
        run("security", "verify-cert", "-L", "-p", "basic", "-c", leaf, "-c", intermediate, "-c", anchor)
        x509 = ("x509", "-inform", "DER", "-in", leaf, "-noout")
        subject = run("openssl", *x509, "-subject", "-nameopt", "RFC2253").strip()
        if not re.fullmatch(rb"subject=\s*C=US,O=Apple Inc\.,CN=[a-fA-F0-9]{32}", subject):
            raise ValueError(f"{path.name}: expected anonymous Apple signer")
        public = root / "public.pem"
        public.write_bytes(run("openssl", *x509, "-pubkey"))
        archive = root / "workflow.aar"
        run("aea", "decrypt", "-i", path, "-o", archive, "-sign-pub", public)
        if run("aa", "list", "-i", archive).strip() != b"Shortcut.wflow":
            raise ValueError(f"{path.name}: unexpected archive contents")
        run("aa", "extract", "-i", archive, "-d", root / "contents")
        workflow = plistlib.loads((root / "contents" / "Shortcut.wflow").read_bytes())
        if workflow["WFWorkflowActions"] != actions or workflow["WFWorkflowTypes"]:
            raise ValueError(f"{path.name}: unexpected actions or triggers")
        print(f"{path.name}: verified")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--sign", action="store_true", help="regenerate via Apple signing")
    args = parser.parse_args()
    with TemporaryDirectory() as work:
        signed = Path(work)
        for key, (action, params) in COMMANDS.items():
            filename = f"OpenSAB {key}.shortcut"
            actions = [{
                "WFWorkflowActionIdentifier": f"is.workflow.actions.{action}",
                "WFWorkflowActionParameters": params,
            }]
            if args.sign:
                source = signed / "unsigned" / filename
                source.parent.mkdir(exist_ok=True)
                source.write_bytes(plistlib.dumps({
                    "WFWorkflowActions": actions,
                    "WFWorkflowTypes": [],
                    "WFWorkflowIcon": {
                        "WFWorkflowIconGlyphNumber": 61440,
                        "WFWorkflowIconStartColor": 4271458815,
                    },
                }, fmt=plistlib.FMT_BINARY))
                run("shortcuts", "sign", "--mode", "anyone", "--input", source, "--output", signed / filename)
            verify((signed if args.sign else DESTINATION) / filename, actions)
        if args.sign:
            DESTINATION.mkdir(parents=True, exist_ok=True)
            for key in COMMANDS:
                filename = f"OpenSAB {key}.shortcut"
                (DESTINATION / filename).write_bytes((signed / filename).read_bytes())


if __name__ == "__main__":
    main()
