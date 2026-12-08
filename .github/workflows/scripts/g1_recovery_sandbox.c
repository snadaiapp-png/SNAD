/* Defense in depth for the disposable PostgreSQL server only.
 * Landlock ABI >=4: filesystem allowlist, no outbound TCP connect,
 * one TCP bind port. Seccomp: no external AF_UNIX/other socket domains,
 * no selected namespace/descriptor escalation syscalls. Not a VM boundary.
 */
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <linux/landlock.h>
#include <sched.h>
#include <seccomp.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <sys/prctl.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <unistd.h>
#include <string.h>

#ifndef LANDLOCK_ACCESS_FS_REFER
#define LANDLOCK_ACCESS_FS_REFER (1ULL << 13)
#endif
#ifndef LANDLOCK_ACCESS_FS_TRUNCATE
#define LANDLOCK_ACCESS_FS_TRUNCATE (1ULL << 14)
#endif
/* ABI 4 UAPI, independent of build headers' ruleset struct size. */
#define LL_BIND (1ULL << 0)
#define LL_CONNECT (1ULL << 1)
struct g1_ruleset { uint64_t fs, net; };
struct g1_port { uint64_t access, port; };

static void die(void) {
    fputs("RECOVERY_EXECUTION_SANDBOX_FAILED_CLOSED\n", stderr);
    _exit(125);
}
static void allow_path(int fd, const char *path, uint64_t access, int optional) {
    int p = open(path, O_PATH | O_CLOEXEC);
    if (p < 0) {
        if (optional && errno == ENOENT) return;
        die();
    }
    struct landlock_path_beneath_attr rule = {
        .allowed_access = access, .parent_fd = p
    };
    if (syscall(SYS_landlock_add_rule, fd, LANDLOCK_RULE_PATH_BENEATH, &rule, 0)) die();
    close(p);
}
static void restrict_fs(const char *target) {
    long abi = syscall(SYS_landlock_create_ruleset, NULL, 0, LANDLOCK_CREATE_RULESET_VERSION);
    if (abi < 4) die();
    const uint64_t read_dir = LANDLOCK_ACCESS_FS_READ_FILE | LANDLOCK_ACCESS_FS_READ_DIR;
    const uint64_t read_exec = read_dir | LANDLOCK_ACCESS_FS_EXECUTE;
    const uint64_t files = LANDLOCK_ACCESS_FS_WRITE_FILE | LANDLOCK_ACCESS_FS_REMOVE_DIR |
        LANDLOCK_ACCESS_FS_REMOVE_FILE | LANDLOCK_ACCESS_FS_MAKE_DIR |
        LANDLOCK_ACCESS_FS_MAKE_REG | LANDLOCK_ACCESS_FS_MAKE_SYM |
        LANDLOCK_ACCESS_FS_REFER | LANDLOCK_ACCESS_FS_TRUNCATE;
    struct g1_ruleset rules = {
        .fs = read_exec | files | LANDLOCK_ACCESS_FS_MAKE_CHAR |
              LANDLOCK_ACCESS_FS_MAKE_BLOCK | LANDLOCK_ACCESS_FS_MAKE_FIFO |
              LANDLOCK_ACCESS_FS_MAKE_SOCK,
        .net = LL_BIND | LL_CONNECT
    };
    int fd = syscall(SYS_landlock_create_ruleset, &rules, sizeof(rules), 0);
    if (fd < 0) die();
    allow_path(fd, target, read_dir | files, 0);
    allow_path(fd, "/usr/bin", read_exec, 0);
    allow_path(fd, "/usr/lib", read_exec, 0);
    allow_path(fd, "/usr/share", read_dir, 0);
    allow_path(fd, "/lib", read_exec, 1);
    allow_path(fd, "/lib64", read_exec, 1);
    const char *config[] = {"/etc/ld.so.cache", "/etc/passwd", "/etc/group",
        "/etc/nsswitch.conf", "/etc/localtime", "/etc/hosts", "/etc/resolv.conf",
        "/etc/gai.conf", "/dev/urandom", "/dev/random", "/dev/zero"};
    for (size_t i=0; i<sizeof(config)/sizeof(config[0]); i++)
        allow_path(fd, config[i], LANDLOCK_ACCESS_FS_READ_FILE, 1);
    allow_path(fd, "/dev/null", LANDLOCK_ACCESS_FS_READ_FILE | LANDLOCK_ACCESS_FS_WRITE_FILE, 0);
    struct g1_port port = {.access = LL_BIND, .port = 55439};
    if (syscall(SYS_landlock_add_rule, fd, 2 /* LANDLOCK_RULE_NET_PORT */, &port, 0)) die();
    if (syscall(SYS_landlock_restrict_self, fd, 0)) die();
    close(fd);
}
static void restrict_syscalls(void) {
    scmp_filter_ctx ctx = seccomp_init(SCMP_ACT_ALLOW);
    if (!ctx) die();
    /* Only IPv4 sockets. Anonymous socketpair is not a host listener. */
    if (seccomp_rule_add(ctx, SCMP_ACT_ERRNO(EPERM), SCMP_SYS(socket), 1,
                         SCMP_A0(SCMP_CMP_NE, AF_INET))) die();
    const char *blocked[] = {"io_uring_setup", "io_uring_enter", "io_uring_register",
        "bpf", "ptrace", "process_vm_readv", "process_vm_writev", "pidfd_getfd",
        "keyctl", "add_key", "request_key", "unshare", "setns", "mount", "umount2",
        "open_by_handle_at", "userfaultfd", "perf_event_open", "open_tree",
        "move_mount", "fsopen", "fsmount", "fspick", "mount_setattr"};
    for (size_t i=0; i<sizeof(blocked)/sizeof(blocked[0]); i++) {
        int nr=seccomp_syscall_resolve_name(blocked[i]);
        if (nr == __NR_SCMP_ERROR || seccomp_rule_add(ctx, SCMP_ACT_ERRNO(EPERM), nr, 0)) die();
    }
    /* libc can fall back to clone, but no new namespaces. */
    if (seccomp_rule_add(ctx, SCMP_ACT_ERRNO(ENOSYS), SCMP_SYS(clone3), 0)) die();
    const unsigned long ns[] = {CLONE_NEWNS, CLONE_NEWUSER, CLONE_NEWNET,
        CLONE_NEWPID, CLONE_NEWIPC, CLONE_NEWUTS, CLONE_NEWCGROUP};
    for (size_t i=0; i<sizeof(ns)/sizeof(ns[0]); i++)
        if (seccomp_rule_add(ctx, SCMP_ACT_ERRNO(EPERM), SCMP_SYS(clone), 1,
                             SCMP_A0(SCMP_CMP_MASKED_EQ, ns[i], ns[i]))) die();
    if (seccomp_load(ctx)) die();
    seccomp_release(ctx);
}
int main(int argc, char **argv) {
    struct stat st;
    char target[PATH_MAX];
    const char *prefix = "/tmp/g1-target.";
    size_t n = strlen(prefix);
    if (argc < 4 || strcmp(argv[2], "--") || getuid() == 0 || geteuid() != getuid() ||
        !realpath(argv[1], target) || strcmp(target, argv[1]) ||
        strncmp(target, prefix, n) || strlen(target) != n+8+7 ||
        strspn(target+n, "0123456789abcdef") != 8 || strcmp(target+n+8, "/target") ||
        stat(target, &st) || !S_ISDIR(st.st_mode) || st.st_uid != getuid() ||
        (st.st_mode & 0777) != 0700 || argv[3][0] != '/') die();
    if (chdir(target) || prctl(PR_SET_NO_NEW_PRIVS, 1, 0, 0, 0)) die();
    /* No inherited secret/host descriptors beyond explicitly supplied stdio. */
    if (syscall(SYS_close_range, 3U, UINT_MAX, 0)) die();
    restrict_fs(target);
    restrict_syscalls();
    execv(argv[3], &argv[3]);
    die();
}
