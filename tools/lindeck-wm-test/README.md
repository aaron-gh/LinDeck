# lindeck-wm tests

Tests of LinDeck Classic (`app/src/main/assets/distro/lindeckwm`: lindeck-wm, Explorer, Task Manager)
in an X server, as the Arch Linux ARM image runs them. Keys go in through xdotool. The results are
the X server's properties (`_NET_ACTIVE_WINDOW`) and AT-SPI's focus events, which `listen.py`
writes as a screen reader receives them: a GTK tree view's focus is its focused cell, as in LINDA.

    ./build-image.sh      # once: the Docker image lindeck-wmtest (arm64)
    ./run.sh              # every test
    ./run.sh explorer     # the tests whose names contain "explorer"

`SHOTS=1 ./run.sh NAME` also saves the screenshots some tests take in `shots/`. Helpers for tests:
`shot.py` (screenshot and XTEST keys), `sni_item.py` (a StatusNotifierItem), `status_icon.py` (an X
system tray icon).

Each test starts the window manager again. `test.py` has the tests; on a failure it prints the end
of the window manager's log, with debug messages (LINDECK_WM_DEBUG=1).
