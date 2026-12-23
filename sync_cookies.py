"""One-click helper to save media-site cookies from your local browser into cookies.txt + cookies.json."""

from __future__ import annotations

import base64
import sys
from pathlib import Path

from downloader import sync_cookies_from_browser


def main() -> None:
    browser = sys.argv[1] if len(sys.argv) > 1 and not sys.argv[1].startswith("--") else "auto"
    copy_b64 = "--copy-b64" in sys.argv
    print(f"Syncing media-site cookies from browser: {browser} ...")
    try:
        res = sync_cookies_from_browser(browser=browser)
    except Exception as exc:
        print(f"\nERROR: {exc}")
        print("\nTip: Close Chrome/Edge completely before running, or run: python sync_cookies.py firefox")
        sys.exit(1)

    print(
        f"\nSUCCESS! Saved {res['cookie_count']} cookies from {res['browser'].title()} "
        f"({len(res['domains'])} domains: {', '.join(res['domains'][:6])}{'...' if len(res['domains']) > 6 else ''})"
    )
    print(f"  - {res['cookies_file']}")
    print(f"  - {res['cookies_json_file']}")

    if copy_b64:
        b64 = base64.b64encode(Path(res["cookies_file"]).read_bytes()).decode("ascii")
        try:
            import pyperclip
            pyperclip.copy(b64)
            print("\nCopied COOKIES_TXT_B64 to clipboard! Paste it into Vercel Environment Variables.")
        except Exception:
            print("\nCOOKIES_TXT_B64:\n" + b64)


if __name__ == "__main__":
    main()
