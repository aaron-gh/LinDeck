#!/system/bin/sh
# A virtual USB security key in an Android emulator, for testing SecurityKeys without a key: a
# configfs HID gadget with the FIDO report descriptor on the emulator kernel's dummy USB controller,
# which Android's USB host sees as a connected device, and fidogadget answering CTAPHID on
# /dev/hidg0. Runs as root (adb root) from /data/local/tmp/fido, with fidogadget there.
#
#   gadget.sh up [VID PID]   bind the gadget (and make it, with VID:PID, 1209:0001 by default) and
#                            start fidogadget, which logs requests to gadget.log
#   gadget.sh down           stop fidogadget and unbind the gadget ("disconnect")
#
# The emulator image needs the USB host feature, which emulator images lack. Start the emulator with
# -writable-system, then: adb root; adb remount; adb reboot; adb root; adb remount;
# adb push android.hardware.usb.host.xml /system/etc/permissions/; adb reboot. The XML file is
#   <permissions><feature name="android.hardware.usb.host" /></permissions>
#
# Android's kernel can't make a second gadget until a reboot, so the gadget stays after down, with
# the IDs of the first up. Rebinding while fidogadget has /dev/hidg0 open leaves it without
# requests, and stopping it afterwards crashed the emulator: down stops it before unbinding.
#
# Build fidogadget with the NDK:
#   clang --target=aarch64-linux-android31 -O2 -static -o fidogadget fidogadget.c
G=/config/usb_gadget/fido
D=$(dirname "$0")
if [ "$1" = down ]; then
	pkill -x fidogadget
	sleep 1
	echo "" >$G/UDC
	exit 0
fi
if [ ! -d $G ]; then
	mkdir -p $G/strings/0x409 $G/configs/c.1/strings/0x409 $G/functions/hid.usb0
	echo "${2:-0x1209}" >$G/idVendor
	echo "${3:-0x0001}" >$G/idProduct
	echo 0x0100 >$G/bcdDevice
	echo 0x0200 >$G/bcdUSB
	echo "LinDeck test" >$G/strings/0x409/manufacturer
	echo "Virtual FIDO key" >$G/strings/0x409/product
	echo "0001" >$G/strings/0x409/serialnumber
	echo "FIDO" >$G/configs/c.1/strings/0x409/configuration
	echo 100 >$G/configs/c.1/MaxPower
	echo 0 >$G/functions/hid.usb0/protocol
	echo 0 >$G/functions/hid.usb0/subclass
	echo 64 >$G/functions/hid.usb0/report_length
	# Usage page 0xF1D0, 64-byte input and output reports.
	printf '\006\320\361\011\001\241\001\011\040\025\000\046\377\000\165\010\225\100\201\002\011\041\025\000\046\377\000\165\010\225\100\221\002\300' \
		>$G/functions/hid.usb0/report_desc
	ln -s $G/functions/hid.usb0 $G/configs/c.1/hid.usb0
fi
echo dummy_udc.0 >$G/UDC
sleep 1
"$D/fidogadget" >"$D/gadget.log" 2>&1 &
