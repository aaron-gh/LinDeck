#!/bin/bash
# Prints the CPUs with at least 70% of the highest capacity (EAS cpu_capacity), such as "6,7", when
# that is not every CPU: on phones whose slow cores are much slower, such as the Q25 (Cortex-A55 348,
# Cortex-A76 1024). Prints nothing when every CPU qualifies or capacities are not readable.
max=0
for c in /sys/devices/system/cpu/cpu[0-9]*; do
	cap=$(cat "$c/cpu_capacity" 2>/dev/null) || exit 0
	[ "$cap" -gt "$max" ] && max=$cap
done
list="" all=""
for c in /sys/devices/system/cpu/cpu[0-9]*; do
	cap=$(cat "$c/cpu_capacity")
	all="$all,${c##*cpu}"
	[ $((cap * 10)) -ge $((max * 7)) ] && list="$list,${c##*cpu}"
done
[ "$list" != "$all" ] && echo "${list#,}"
exit 0
