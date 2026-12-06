/*
 * LinDeck: proot extension that turns setuid(2), setgid(2) and the rest of
 * their family into calls that succeed and change nothing.
 *
 * LinDeck runs its desktop session with the app's real UID instead of
 * faking IDs with --change-id: fake_id0 stops every fstat(2), stat(2),
 * sendmsg(2) and getuid(2), which D-Bus, AT-SPI and X clients make all the
 * time. Android's app seccomp policy rejects the set*id(2) family, so
 * programs that drop privileges to the IDs they already have, such as the
 * X server before it runs xkbcomp, fail. This extension handles just those
 * calls: traced through proot's seccomp filter, or caught as SIGSYS when
 * the system policy rejects them.
 */

#include <stdbool.h>

#include "extension/extension.h"
#include "tracee/tracee.h"
#include "tracee/reg.h"
#include "syscall/sysnum.h"
#include "syscall/seccomp.h"
#include "attribute.h"

static FilteredSysnum filtered_sysnums[] = {
	{ PR_setuid,		FILTER_SYSEXIT },
	{ PR_setuid32,		FILTER_SYSEXIT },
	{ PR_setgid,		FILTER_SYSEXIT },
	{ PR_setgid32,		FILTER_SYSEXIT },
	{ PR_setreuid,		FILTER_SYSEXIT },
	{ PR_setreuid32,	FILTER_SYSEXIT },
	{ PR_setregid,		FILTER_SYSEXIT },
	{ PR_setregid32,	FILTER_SYSEXIT },
	{ PR_setresuid,		FILTER_SYSEXIT },
	{ PR_setresuid32,	FILTER_SYSEXIT },
	{ PR_setresgid,		FILTER_SYSEXIT },
	{ PR_setresgid32,	FILTER_SYSEXIT },
	{ PR_setfsuid,		FILTER_SYSEXIT },
	{ PR_setfsuid32,	FILTER_SYSEXIT },
	{ PR_setfsgid,		FILTER_SYSEXIT },
	{ PR_setfsgid32,	FILTER_SYSEXIT },
	{ PR_setgroups,		FILTER_SYSEXIT },
	{ PR_setgroups32,	FILTER_SYSEXIT },
	FILTERED_SYSNUM_END,
};

static bool is_setid(Sysnum sysnum)
{
	const FilteredSysnum *f;
	for (f = filtered_sysnums; f->value != PR_void; f++) {
		if (f->value == sysnum)
			return true;
	}
	return false;
}

int ignore_setid_callback(Extension *extension, ExtensionEvent event,
			  intptr_t data1 UNUSED, intptr_t data2 UNUSED)
{
	switch (event) {
	case INITIALIZATION:
		extension->filtered_sysnums = filtered_sysnums;
		return 0;

	case SIGSYS_OCC:
		/* Rejected by the system's seccomp policy: report success.  */
		return is_setid(get_sysnum(TRACEE(extension), CURRENT)) ? 1 : 0;

	case SYSCALL_ENTER_END: {
		Tracee *tracee = TRACEE(extension);
		if (is_setid(get_sysnum(tracee, ORIGINAL)))
			set_sysnum(tracee, PR_void);
		return 0;
	}

	case SYSCALL_EXIT_END: {
		Tracee *tracee = TRACEE(extension);
		if (is_setid(get_sysnum(tracee, ORIGINAL)))
			poke_reg(tracee, SYSARG_RESULT, 0);
		return 0;
	}

	default:
		return 0;
	}
}
