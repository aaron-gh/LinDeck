#!/usr/bin/env python3
"""LinDeck's file manager (Explorer) (lindeckwm/explorer.py)."""
import os
import sys

sys.dont_write_bytecode = True
sys.path.insert(0, os.path.dirname(os.path.realpath(__file__)))
from lindeckwm.explorer import main  # noqa: E402

sys.exit(main())
