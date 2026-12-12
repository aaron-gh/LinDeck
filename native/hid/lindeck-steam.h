/* Steam's workarounds (lindeck-steam.c). */
#ifndef LINDECK_STEAM_H
#define LINDECK_STEAM_H

/* A descriptor of /proc/<pid>/status without its TracerPid for Steam's programs, or -2. */
int lindeckSteamStatus(const char *path, int flags);

/* A program Steam's launcher started (LINDECK_STEAM=1), the client or a game. */
int lindeckSteamProcess(void);

/* A program Steam started that isn't the client itself: a game or its launcher. */
int lindeckSteamGame(void);

#endif
