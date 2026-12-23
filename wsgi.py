"""Production WSGI entrypoint for Render (runs with gunicorn -w 1 --threads 12)."""

import os

from app import app, tg_bot  # noqa: F401

# Start Telegram bot polling exactly once inside the single gunicorn worker
if tg_bot and not os.environ.get("VERCEL"):
    tg_bot.start()
