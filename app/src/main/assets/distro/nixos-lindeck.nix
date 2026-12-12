# LinDeck's NixOS module: NixOS in LinDeck's gVisor sandbox, and LinDeck's session. LinDeck
# replaces this file (nixos-setup.sh); /etc/nixos/lindeck-local.nix has this installation's settings,
# and /etc/nixos/configuration.nix is the user's.
{ config, lib, pkgs, ... }:

let
  cfg = config.lindeck;
  # LinDeck's scripts: keyinject.py (Xlib), launcher.py, brailled.py, terminal-pty.py, rootd.py,
  # lindeck-logind.py (PyGObject).
  python = pkgs.python3.withPackages (ps: with ps; [ python-xlib evdev dbus-python pygobject3 ]);
in
{
  imports = lib.optional (builtins.pathExists ./lindeck-local.nix) ./lindeck-local.nix;

  options.lindeck = {
    uid = lib.mkOption {
      type = lib.types.int;
      default = 1000;
      description = "UID of the user account: LinDeck's Android app UID, which sessions run with.";
    };
    gid = lib.mkOption {
      type = lib.types.int;
      default = 1000;
      description = "GID of the user's group: LinDeck's Android app GID.";
    };
    session.enable = lib.mkEnableOption "LinDeck's session: the X server, D-Bus and the programs LinDeck's scripts use";
    desktop.enable = lib.mkEnableOption "LinDeck's desktop: MATE, Orca with eSpeak NG, and Firefox";
  };

  config = lib.mkMerge [
    {
      # gVisor uses Android's network: no interfaces, DHCP or firewall.
      networking.hostName = "lindeck";
      networking.useDHCP = false;
      networking.useHostResolvConf = false;
      networking.resolvconf.enable = false;
      environment.etc."resolv.conf".text = ''
        nameserver 1.1.1.1
        nameserver 8.8.8.8
      '';
      networking.firewall.enable = false;
      systemd.network.enable = false;
      services.resolved.enable = false;

      # The user account of sessions and of commands as the user, with the app's IDs.
      users.users.user = {
        isNormalUser = true;
        uid = cfg.uid;
        group = "user";
        extraGroups = [ "wheel" "audio" "video" ];
      };
      users.groups.user.gid = cfg.gid;
      security.sudo.wheelNeedsPassword = false;

      # Flakes, for LINDA (nixos-linda.sh). Hard links are copies in the sandbox.
      nix.settings.experimental-features = [ "nix-command" "flakes" ];
      # Builds run as root: the sandbox reports symlinks as root's, whoever made them, and Nix
      # refuses build outputs with files that the build user doesn't own.
      nix.settings.build-users-group = lib.mkForce "";
      # The sandbox shows Nix no network interface but loopback, and the nix command then turns off
      # downloads from cache.nixos.org and limits other downloads, unless these are set.
      nix.settings.substitute = true;
      nix.settings.connect-timeout = 30;
      nix.settings.download-attempts = 5;
      nix.settings.tarball-ttl = 3600;
      nix.settings.auto-optimise-store = false;
      # Old systems and builds go; the phone's storage is small.
      nix.gc = {
        automatic = true;
        dates = "weekly";
        options = "--delete-older-than 14d";
      };

      # gVisor has no ramfs.
      boot.specialFileSystems."/run/keys".fsType = lib.mkForce "tmpfs";

      # No kernel variables, devices or device events in the sandbox.
      systemd.suppressedSystemUnits = [
        "systemd-sysctl.service"
        "systemd-udevd.service"
        "systemd-udevd-control.socket"
        "systemd-udevd-kernel.socket"
        "systemd-udevd-varlink.socket"
        "systemd-udev-trigger.service"
        "systemd-udev-settle.service"
        # LinDeck's logind (lindeck-logind.py) has the session and the seat's devices (VirtualSeat).
        "systemd-logind.service"
      ];

      # LinDeck's logind, run by the session's user, has the name org.freedesktop.login1; it writes
      # the session's files for sd-login, and linda-keyd makes its socket.
      services.dbus.packages = [
        (pkgs.writeTextDir "share/dbus-1/system.d/lindeck-logind.conf" ''
          <!DOCTYPE busconfig PUBLIC "-//freedesktop//DTD D-Bus Bus Configuration 1.0//EN"
           "http://www.freedesktop.org/standards/dbus/1.0/busconfig.dtd">
          <busconfig>
            <policy context="default">
              <allow own="org.freedesktop.login1"/>
              <allow send_destination="org.freedesktop.login1"/>
            </policy>
          </busconfig>
        '')
      ];
      systemd.tmpfiles.rules = [
        "d /run/systemd/sessions 0755 user user -"
        "d /run/systemd/users 0755 user user -"
        "d /run/systemd/seats 0755 user user -"
        "d /run/linda-keyd 0755 user user -"
      ];

      # Not built: the NixOS manual (built on the phone) and SSH.
      documentation.nixos.enable = false;
      services.openssh.enable = false;

      # USB security keys from Android as hidraw devices: LinDeck keeps liblindeck-hid.so in
      # /run/lindeck/lib (NixOS's glibc reads /etc/ld-nix.so.preload, not /etc/ld.so.preload).
      environment.etc."ld-nix.so.preload".text = lib.mkAfter ''
        /run/lindeck/lib/liblindeck-hid.so
      '';

      # LinDeck's scripts start with #!/bin/bash.
      system.activationScripts.lindeck-bash = ''
        ln -sfn /run/current-system/sw/bin/bash /bin/.bash.tmp
        mv /bin/.bash.tmp /bin/bash
      '';
    }

    (lib.mkIf (cfg.session.enable || cfg.desktop.enable) {
      environment.systemPackages = with pkgs; [
        python
        xauth
        xdpyinfo
        setxkbmap
        xkbcomp
        procps
        psmisc
        alsa-utils
        pulseaudio
      ];
      # LinDeck's Python scripts start with #!/usr/bin/python3; Terminal uses it for its terminal.
      system.activationScripts.lindeck-python = ''
        mkdir -p /usr/bin
        ln -sfn ${python}/bin/python3 /usr/bin/.python3.tmp
        mv /usr/bin/.python3.tmp /usr/bin/python3
      '';
      fonts.packages = with pkgs; [ dejavu_fonts font-misc-misc font-cursor-misc ];
      services.gnome.at-spi2-core.enable = true;
      programs.dconf.enable = true;
      # ALSA programs play through LinDeck's PulseAudio server.
      environment.etc."asound.conf".text = ''
        pcm_type.pulse { lib "${pkgs.alsa-plugins}/lib/alsa-lib/libasound_module_pcm_pulse.so" }
        ctl_type.pulse { lib "${pkgs.alsa-plugins}/lib/alsa-lib/libasound_module_ctl_pulse.so" }
        pcm.!default { type pulse }
        ctl.!default { type pulse }
      '';
    })

    (lib.mkIf cfg.desktop.enable {
      # MATE without a display manager: LinDeck's session starts it.
      services.xserver.desktopManager.mate.enable = true;
      environment.mate.excludePackages = with pkgs; [ mate-screensaver mate-power-manager mate-user-guide yelp ];
      services.orca.enable = true;
      # eSpeak NG speaks, as on Debian (nixpkgs' configuration names no default module).
      services.speechd.config = builtins.readFile "${pkgs.speechd}/etc/speech-dispatcher/speechd.conf" + ''
        DefaultModule espeak-ng
      '';
      services.speechd.modules.espeak-ng =
        builtins.readFile "${pkgs.speechd}/etc/speech-dispatcher/modules/espeak-ng.conf";
      environment.systemPackages = with pkgs; [ firefox espeak-ng ];
    })
  ];
}
