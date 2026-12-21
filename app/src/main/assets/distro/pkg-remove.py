#!/usr/bin/python3
"""Removes exactly the given packages, leaving out those another installed package depends on.

pkg-remove.py DISTRO PACKAGE... (as root; distro.sh's pkg_remove_only). Nothing outside the list is
removed: no package that depends on one in it (apt and dnf would remove those too), and no
dependency that isn't in it (no autoremove). For Remove a Desktop, with the list of packages the
desktop's install added (desktops.sh).
"""

import os
import re
import subprocess
import sys

APT_ENV = dict(os.environ, DEBIAN_FRONTEND="noninteractive")
# apt's progress lines on standard output, for the app's progress bar (as in software.py).
APT_GET = ["/bin/sh", "-c", 'exec apt-get -o APT::Status-Fd=3 "$@" 3>&1', "apt-get"]


def run(*argv):
	return subprocess.run(argv, capture_output=True, text=True, env=APT_ENV)


def installed(distro):
	if distro in ("debian", "ubuntu"):
		out = run("dpkg-query", "-W", "-f=${Package}\t${db:Status-Abbrev}\n").stdout
		return {n for n, _, s in (l.partition("\t") for l in out.splitlines()) if s.startswith("ii")}
	if distro == "fedora":
		return set(run("rpm", "-qa", "--qf", "%{NAME}\n").stdout.split())
	if distro == "arch":
		return set(run("pacman", "-Qq").stdout.split())
	return set()


def dependency_names(field):
	"""Package names in a Depends field: "a (>= 1), b:any | c"."""
	names = set()
	for alt in re.split(r"[,|]", field):
		name = alt.strip().split(" ")[0].split(":")[0]
		if name:
			names.add(name)
	return names


def deb_needed(packages):
	"""Those of packages that apt would remove other packages with: what those others depend on."""
	sim = run("apt-get", "-s", "purge", *packages)
	if sim.returncode != 0:
		print(sim.stdout + sim.stderr, flush=True)
		return None
	removed = {m.group(1).split(":")[0] for m in re.finditer(r"^Purg (\S+)", sim.stdout, re.M)}
	others = removed - packages
	if not others:
		return set()
	needed = dependency_names(run("dpkg-query", "-W", "-f=${Depends}, ${Pre-Depends},\n", *others).stdout)
	# Virtual packages: the packages that provide them.
	for line in run("dpkg-query", "-W", "-f=${Package}\t${Provides}\n", *packages).stdout.splitlines():
		name, _, provides = line.partition("\t")
		if dependency_names(provides) & needed:
			needed.add(name)
	if not needed & packages:
		print("apt would also remove " + " ".join(sorted(others)), flush=True)
		return None
	return needed & packages


def arch_needed(packages):
	r = run("pacman", "-R", "--print", *sorted(packages))
	if r.returncode == 0:
		return set()
	needed = set(re.findall(r"removing (\S+) breaks dependency", r.stdout + r.stderr))
	if not needed:
		print(r.stdout + r.stderr, flush=True)
		return None
	return needed & packages


def rpm_needed(packages):
	r = run("rpm", "-e", "--test", *sorted(packages))
	if r.returncode == 0:
		return set()
	needed = set()
	for cap in re.findall(r"^\s*(.+?) is needed by ", r.stdout + r.stderr, re.M):
		needed |= set(run("rpm", "-q", "--whatprovides", cap, "--qf", "%{NAME}\n").stdout.split())
	if not needed & packages:
		print(r.stdout + r.stderr, flush=True)
		return None
	return needed & packages


def main(argv):
	distro, wanted = argv[0], set(argv[1:])
	packages = wanted & installed(distro)
	needed_by = {"debian": deb_needed, "ubuntu": deb_needed, "arch": arch_needed, "fedora": rpm_needed}.get(distro)
	if needed_by is None:
		print(f"Unsupported distribution {distro}", flush=True)
		return 1
	while packages:
		needed = needed_by(packages)
		if needed is None:
			return 1
		if not needed:
			break
		packages -= needed
	kept = sorted((wanted & installed(distro)) - packages)
	if kept:
		print("Kept, other packages depend on them: " + " ".join(kept), flush=True)
	if not packages:
		print("No packages to remove", flush=True)
		return 0
	names = sorted(packages)
	if distro in ("debian", "ubuntu"):
		return subprocess.run([*APT_GET, "purge", "-y", *names], env=APT_ENV).returncode
	if distro == "arch":
		return subprocess.run(["pacman", "-Rn", "--noconfirm", *names]).returncode
	return subprocess.run(["rpm", "-e", *names]).returncode


if __name__ == "__main__":
	sys.exit(main(sys.argv[1:]))
