#!/usr/bin/env python3
"""LinDeck Classic's Picture Viewer (lindeckwm/picture.py)."""
import os
import sys

sys.dont_write_bytecode = True
sys.path.insert(0, os.path.dirname(os.path.realpath(__file__)))
from lindeckwm.picture import main  # noqa: E402

sys.exit(main())
