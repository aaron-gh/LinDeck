# Startup file of the Terminal screen's shell (Terminal.java): an interactive bash on the
# pseudo-terminal of terminal-pty.py, or reading a pipe without Python. Lines that start with the RS
# character (\036) are markers for the screen:
#   pid N tty|pipe     the shell's process ID, and whether it runs on a terminal
#   prompt STATUS DIR  bash waits for a command; exit status of the last one, working directory
#   more               bash waits for the rest of a command
[ -r /etc/profile ] && . /etc/profile
[ -r ~/.bashrc ] && . ~/.bashrc
# Plain output: no colours, cursor movement or pagers.
export TERM=dumb NO_COLOR=1 PAGER=cat GIT_PAGER=cat MANPAGER=cat SYSTEMD_PAGER=
# Package configuration questions as lines of text.
export DEBIAN_FRONTEND=readline
PS1=''
PS2=$'\036more\n'
unset PROMPT_COMMAND
PROMPT_COMMAND='printf "\036prompt %s %s\n" "$?" "$PWD"'
if [ -t 0 ]; then
	printf '\036pid %s tty\n' "$$"
else
	printf '\036pid %s pipe\n' "$$"
fi
