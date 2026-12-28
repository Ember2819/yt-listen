// Keep the JVM classpath relative to lib/app so the startup archive works
// after extraction in any location. Resolve /usr/bin/listen symlinks first.
#define _GNU_SOURCE
#include <errno.h>
#include <limits.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

static int enter_app_dir(void) {
    char exe[PATH_MAX];
    ssize_t length = readlink("/proc/self/exe", exe, sizeof exe);
    if (length < 0) return -1;
    if (length == sizeof exe) {
        errno = ENAMETOOLONG;
        return -1;
    }
    exe[length] = '\0';
    char *name = strrchr(exe, '/');
    if (!name) {
        errno = EINVAL;
        return -1;
    }
    *name = '\0';
    const char *data = getenv("LISTEN_DATA_DIR");
    if (data && *data && *data != '/') {
        char *cwd = getcwd(NULL, 0);
        char *absolute;
        if (!cwd || asprintf(&absolute, "%s/%s", cwd, data) < 0) return -1;
        if (setenv("LISTEN_DATA_DIR", absolute, 1)) return -1;
        free(cwd);
        free(absolute);
    }
    if (chdir(exe)) return -1;
    return chdir("../lib/app");
}

int main(int argc, char **argv) {
    (void)argc;
    if (enter_app_dir() == 0) {
        argv[0] = "../../bin/ListenHost";
        execv(argv[0], argv);
    }
    perror("Starting Listen");
    return EXIT_FAILURE;
}
