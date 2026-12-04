#define _GNU_SOURCE
#include <android/log.h>
#include <errno.h>
#include <fcntl.h>
#include <grp.h>
#include <limits.h>
#include <sched.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mount.h>
#include <sys/stat.h>
#include <sys/statfs.h>
#include <sys/syscall.h>
#include <sys/types.h>
#include <unistd.h>

#define TAG "WinlatorRootLaunch"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

#ifndef FUSE_SUPER_MAGIC
#define FUSE_SUPER_MAGIC 0x65735546UL
#endif

#define MAX_SPEC_SIZE (2 * 1024 * 1024)
#define MAX_BINDS 32
#define MAX_ARGS 512
#define MAX_ENVS 1024

/*
 * Winlator Safe Root FUSE-Bypass Launcher (librootlaunch.so)
 *
 * LOCKED-BOOTLOADER SAFETY CONTRACT:
 *  - 100% volatile RAM-only runtime setup; NEVER writes /system, /vendor, /odm,
 *    /product, /boot, /init_boot, /vbmeta, /persist, or any block device.
 *  - Isolates all bind mounts inside a private mount namespace
 *    (unshare(CLONE_NEWNS) + MS_REC|MS_PRIVATE), so mounts are invisible to
 *    Android and vanish automatically on exit or crash (zero rm -rf risk).
 *  - Strictly allowlists FUSE bypass targets under /storage/emulated/0 only;
 *    sources are strictly /data/media/0 or /mnt/pass_through/0/emulated/0.
 *  - Pre-flight verifies each direct mount as target appUid + media_rw group
 *    via SYS_setfsuid before permanent privilege drop; any mount that fails
 *    verification is immediately detached so FUSE fallback works cleanly.
 *  - Permanently drops UID/GID back to appUid:appGid before execve() so Wine
 *    prefix files, caches, and signals stay owned by Winlator's app UID.
 *  - Restores full argv + envp (including LD_PRELOAD & LD_LIBRARY_PATH) from
 *    an app-owned binary spec file that is unlinked immediately after reading.
 */

static int has_dotdot_segment(const char *path) {
    if (!path || path[0] != '/') return 1;
    const char *p = path;
    while (*p) {
        while (*p == '/') p++;
        if (!*p) break;
        const char *seg = p;
        while (*p && *p != '/') p++;
        size_t len = (size_t)(p - seg);
        if (len == 2 && seg[0] == '.' && seg[1] == '.') return 1;
    }
    return 0;
}

static int normalize_storage_target(const char *raw, char *out, size_t out_sz) {
    if (!raw || raw[0] != '/' || has_dotdot_segment(raw)) return -1;

    const char *rel = NULL;
    if (strcmp(raw, "/storage/emulated/0") == 0) {
        rel = "";
    } else if (strncmp(raw, "/storage/emulated/0/", 20) == 0) {
        rel = raw + 19;
    } else if (strcmp(raw, "/sdcard") == 0) {
        rel = "";
    } else if (strncmp(raw, "/sdcard/", 8) == 0) {
        rel = raw + 7;
    } else {
        return -1;
    }

    int n = snprintf(out, out_sz, "/storage/emulated/0%s", rel);
    if (n <= 0 || (size_t)n >= out_sz) return -1;

    size_t len = (size_t)n;
    while (len > 1 && out[len - 1] == '/') {
        out[--len] = '\0';
    }
    return 0;
}

static int is_descendant_or_same(const char *parent, const char *child) {
    size_t plen = strlen(parent);
    if (strcmp(parent, child) == 0) return 1;
    return strncmp(parent, child, plen) == 0 && child[plen] == '/';
}

static int is_direct_non_fuse_dir(const char *path) {
    struct stat st;
    if (stat(path, &st) != 0 || !S_ISDIR(st.st_mode)) return 0;
    struct statfs sfs;
    if (statfs(path, &sfs) != 0) return 0;
    if ((unsigned long)sfs.f_type == FUSE_SUPER_MAGIC) return 0;
    return 1;
}

static int apply_app_groups(gid_t app_gid) {
    gid_t full_groups[] = {
        app_gid,
        1023, /* AID_MEDIA_RW */
        1015, /* AID_SDCARD_RW */
        1028, /* AID_SDCARD_R */
        3003, /* AID_INET */
        9997  /* AID_EVERYBODY */
    };
    if (setgroups(sizeof(full_groups) / sizeof(full_groups[0]), full_groups) == 0) {
        return 0;
    }
    gid_t minimal_groups[] = { app_gid, 1023 };
    if (setgroups(2, minimal_groups) == 0) {
        return 0;
    }
    return -1;
}

static int verify_dir_accessible_as_app(const char *path, uid_t app_uid, gid_t app_gid) {
    (void)syscall(SYS_setfsgid, app_gid);
    (void)syscall(SYS_setfsuid, app_uid);
    int fd = open(path, O_RDONLY | O_DIRECTORY | O_CLOEXEC);
    int saved_err = errno;
    (void)syscall(SYS_setfsuid, (uid_t)0);
    (void)syscall(SYS_setfsgid, (gid_t)0);
    if (fd >= 0) {
        close(fd);
        return 0;
    }
    errno = saved_err;
    return -1;
}

static int compare_str_len(const void *a, const void *b) {
    const char *sa = *(const char *const *)a;
    const char *sb = *(const char *const *)b;
    size_t la = strlen(sa);
    size_t lb = strlen(sb);
    if (la < lb) return -1;
    if (la > lb) return 1;
    return strcmp(sa, sb);
}

static const char *next_cstr(const char *buf, size_t len, size_t *pos) {
    if (*pos >= len) return NULL;
    const char *start = buf + *pos;
    const void *nul = memchr(start, '\0', len - *pos);
    if (!nul) return NULL;
    *pos = (size_t)((const char *)nul - buf) + 1;
    return start;
}

static void write_status_file(const char *status_path, int fuse_bypassed, int fuse_ro) {
    if (!status_path || !status_path[0]) return;
    int fd = open(status_path, O_WRONLY | O_CREAT | O_TRUNC | O_NOFOLLOW | O_CLOEXEC, 0600);
    if (fd < 0) return;
    char msg[160];
    int n = snprintf(msg, sizeof(msg),
                     "pid=%d\nfuse_bypassed=%d\nfuse_ro=%d\n",
                     (int)getpid(),
                     fuse_bypassed,
                     fuse_ro);
    if (n > 0) {
        (void)write(fd, msg, (size_t)n);
    }
    close(fd);
}

int main(int argc, char **argv) {
    if (argc < 3) {
        LOGE("Usage: librootlaunch.so <spec_path> <expected_uid>");
        return 126;
    }

    const char *spec_path = argv[1];
    unsigned long expected_uid_ul = strtoul(argv[2], NULL, 10);
    if (expected_uid_ul < 10000UL || expected_uid_ul > 999999UL) {
        LOGE("Refusing invalid target uid=%lu", expected_uid_ul);
        return 126;
    }
    uid_t expected_uid = (uid_t)expected_uid_ul;

    int sfd = open(spec_path, O_RDONLY | O_NOFOLLOW | O_CLOEXEC);
    if (sfd < 0) {
        LOGE("Failed to open spec file %s (errno=%d)", spec_path, errno);
        return 126;
    }

    struct stat sst;
    if (fstat(sfd, &sst) != 0 || !S_ISREG(sst.st_mode)) {
        close(sfd);
        LOGE("Spec path is not a regular file");
        return 126;
    }
    if (sst.st_uid != expected_uid) {
        close(sfd);
        LOGE("Spec file owner uid=%u does not match expected uid=%u",
             (unsigned)sst.st_uid, (unsigned)expected_uid);
        return 126;
    }
    if (sst.st_size <= 5 || sst.st_size > MAX_SPEC_SIZE) {
        close(sfd);
        LOGE("Spec file size out of bounds: %lld", (long long)sst.st_size);
        return 126;
    }

    size_t spec_len = (size_t)sst.st_size;
    char *spec = (char *)malloc(spec_len + 1);
    if (!spec) {
        close(sfd);
        return 126;
    }
    size_t got = 0;
    while (got < spec_len) {
        ssize_t r = read(sfd, spec + got, spec_len - got);
        if (r <= 0) break;
        got += (size_t)r;
    }
    close(sfd);
    unlink(spec_path);

    if (got != spec_len) {
        free(spec);
        LOGE("Short read on spec file");
        return 126;
    }
    spec[spec_len] = '\0';

    size_t pos = 0;
    const char *magic = next_cstr(spec, spec_len, &pos);
    if (!magic || strcmp(magic, "WLR1") != 0) {
        free(spec);
        LOGE("Invalid spec magic");
        return 126;
    }

    uid_t app_uid = 0;
    gid_t app_gid = 0;
    const char *workdir = NULL;
    const char *status_path = NULL;
    int fuse_ro = 0;
    char *binds[MAX_BINDS];
    int bind_count = 0;

    while (1) {
        const char *line = next_cstr(spec, spec_len, &pos);
        if (!line) {
            LOGE("Unexpected EOF in spec header");
            free(spec);
            return 126;
        }
        if (strcmp(line, "END_HDR") == 0) break;
        if (strncmp(line, "UID=", 4) == 0) {
            app_uid = (uid_t)strtoul(line + 4, NULL, 10);
        } else if (strncmp(line, "GID=", 4) == 0) {
            app_gid = (gid_t)strtoul(line + 4, NULL, 10);
        } else if (strncmp(line, "WORKDIR=", 8) == 0) {
            workdir = line + 8;
        } else if (strncmp(line, "STATUS=", 7) == 0) {
            status_path = line + 7;
        } else if (strncmp(line, "FUSE_RO=", 8) == 0) {
            fuse_ro = (atoi(line + 8) != 0);
        } else if (strncmp(line, "BIND=", 5) == 0) {
            if (bind_count < MAX_BINDS) {
                char norm[PATH_MAX];
                if (normalize_storage_target(line + 5, norm, sizeof(norm)) == 0) {
                    binds[bind_count++] = strdup(norm);
                } else {
                    LOGW("Rejected non-allowlisted bind path: %s", line + 5);
                }
            }
        }
    }

    if (app_uid != expected_uid || app_gid < 10000) {
        LOGE("Refusing mismatched UID/GID (uid=%u gid=%u expected=%u)",
             (unsigned)app_uid, (unsigned)app_gid, (unsigned)expected_uid);
        free(spec);
        return 126;
    }

    const char *argc_line = next_cstr(spec, spec_len, &pos);
    if (!argc_line || strncmp(argc_line, "ARGC=", 5) != 0) {
        free(spec);
        return 126;
    }
    int child_argc = atoi(argc_line + 5);
    if (child_argc <= 0 || child_argc >= MAX_ARGS) {
        free(spec);
        return 126;
    }

    char *child_argv[MAX_ARGS + 1];
    for (int i = 0; i < child_argc; i++) {
        const char *a = next_cstr(spec, spec_len, &pos);
        if (!a) {
            free(spec);
            return 126;
        }
        child_argv[i] = (char *)a;
    }
    child_argv[child_argc] = NULL;

    const char *envc_line = next_cstr(spec, spec_len, &pos);
    if (!envc_line || strncmp(envc_line, "ENVC=", 5) != 0) {
        free(spec);
        return 126;
    }
    int child_envc = atoi(envc_line + 5);
    if (child_envc < 0 || child_envc >= MAX_ENVS) {
        free(spec);
        return 126;
    }

    char *child_envp[MAX_ENVS + 1];
    for (int i = 0; i < child_envc; i++) {
        const char *e = next_cstr(spec, spec_len, &pos);
        if (!e) {
            free(spec);
            return 126;
        }
        child_envp[i] = (char *)e;
    }
    child_envp[child_envc] = NULL;

    /* 1. Apply supplementary storage groups */
    int groups_ok = (geteuid() == 0) ? (apply_app_groups(app_gid) == 0) : 0;

    /* 2. Private mount namespace + verified FUSE bypass mounts */
    int fuse_bypassed = 0;
    if (geteuid() == 0 && bind_count > 0 && groups_ok) {
        if (unshare(CLONE_NEWNS) != 0) {
            LOGW("unshare(CLONE_NEWNS) failed (errno=%d); skipping FUSE bypass", errno);
        } else if (mount(NULL, "/", NULL, MS_REC | MS_PRIVATE, NULL) != 0) {
            LOGW("mount(/, MS_PRIVATE) failed (errno=%d); skipping FUSE bypass", errno);
        } else {
            qsort(binds, (size_t)bind_count, sizeof(char *), compare_str_len);
            const char *mounted[MAX_BINDS];
            int mounted_count = 0;

            for (int i = 0; i < bind_count; i++) {
                const char *target = binds[i];
                if (!target) continue;

                int covered = 0;
                for (int m = 0; m < mounted_count; m++) {
                    if (is_descendant_or_same(mounted[m], target)) {
                        covered = 1;
                        break;
                    }
                }
                if (covered) continue;

                const char *rel = target + 19; /* after "/storage/emulated/0" */
                char lower_primary[PATH_MAX];
                char lower_fallback[PATH_MAX];
                snprintf(lower_primary, sizeof(lower_primary), "/data/media/0%s", rel);
                snprintf(lower_fallback, sizeof(lower_fallback), "/mnt/pass_through/0/emulated/0%s", rel);

                const char *source = NULL;
                if (is_direct_non_fuse_dir(lower_primary)) {
                    source = lower_primary;
                } else if (is_direct_non_fuse_dir(lower_fallback)) {
                    source = lower_fallback;
                } else {
                    LOGW("No non-FUSE lower dir found for %s", target);
                    continue;
                }

                struct stat tst;
                if (stat(target, &tst) != 0 || !S_ISDIR(tst.st_mode)) {
                    LOGW("Target dir missing: %s", target);
                    continue;
                }

                if (mount(source, target, NULL, MS_BIND, NULL) != 0) {
                    LOGW("Bind mount %s -> %s failed (errno=%d)", source, target, errno);
                    continue;
                }

                if (fuse_ro) {
                    if (mount(NULL, target, NULL, MS_BIND | MS_REMOUNT | MS_RDONLY, NULL) != 0) {
                        LOGW("Read-only remount failed for %s (errno=%d); detaching", target, errno);
                        umount2(target, MNT_DETACH);
                        continue;
                    }
                }

                if (verify_dir_accessible_as_app(target, app_uid, app_gid) != 0) {
                    LOGW("Direct mount %s inaccessible as uid=%u (errno=%d); detaching for FUSE fallback",
                         target, (unsigned)app_uid, errno);
                    umount2(target, MNT_DETACH);
                    continue;
                }

                mounted[mounted_count++] = target;
                fuse_bypassed++;
                LOGI("FUSE bypass active (private NS%s): %s -> %s",
                     fuse_ro ? ", RO" : "", source, target);
            }
        }
    }

    /* 3. Permanently drop privileges back to Winlator's app UID/GID */
    if (geteuid() == 0) {
        if (setresgid(app_gid, app_gid, app_gid) != 0) {
            LOGE("setresgid(%u) failed (errno=%d); refusing to exec as root",
                 (unsigned)app_gid, errno);
            return 126;
        }
        if (setresuid(app_uid, app_uid, app_uid) != 0) {
            LOGE("setresuid(%u) failed (errno=%d); refusing to exec as root",
                 (unsigned)app_uid, errno);
            return 126;
        }
    }

    if (geteuid() == 0 || getuid() == 0) {
        LOGE("Safety abort: still uid=0 after privilege drop");
        return 126;
    }

    umask(0002);
    write_status_file(status_path, fuse_bypassed, fuse_ro);

    if (workdir && workdir[0]) {
        if (chdir(workdir) != 0) {
            LOGW("chdir(%s) failed (errno=%d)", workdir, errno);
        }
    }

    /* 4. Exec guest runtime with exact preserved argv + envp */
    execve(child_argv[0], child_argv, child_envp);
    LOGE("execve(%s) failed (errno=%d)", child_argv[0], errno);
    return 127;
}
