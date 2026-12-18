#!/usr/bin/env python3
"""LinDeck's window manager and shell (lindeckwm), started by desktops.sh for the lindeck desktop."""
import os
import sys

sys.dont_write_bytecode = True
sys.path.insert(0, os.path.dirname(os.path.realpath(__file__)))
from lindeckwm.main import main  # noqa: E402

sys.exit(main())
