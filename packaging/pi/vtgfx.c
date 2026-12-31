/*
 * vtgfx - run a command with a Linux virtual terminal in graphics mode.
 *
 * Usage: vtgfx <tty> <command> [args...]      e.g. vtgfx /dev/tty1 java ...
 *
 * A program that draws straight to /dev/fb0 shares the screen with the kernel
 * text console: the cursor blinks through, kernel messages scroll over the
 * picture, and keys typed on the keyboard are echoed. This puts the VT in
 * KD_GRAPHICS mode with keyboard input switched off for as long as the
 * command runs, then restores it. If the tty is not a VT (or cannot be
 * opened) the command runs anyway.
 *
 * Part of codloader; GPL-3.0-or-later.
 */
#include <errno.h>
#include <fcntl.h>
#include <linux/kd.h>
#include <signal.h>
#include <stdio.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/wait.h>
#include <unistd.h>

static pid_t child = -1;

static void forward(int sig) {
    if (child > 0) kill(child, sig);
}

int main(int argc, char **argv) {
    if (argc < 3) {
        fprintf(stderr, "usage: %s <tty> <command> [args...]\n", argv[0]);
        return 2;
    }

    int have_vt = 0, old_kd = KD_TEXT, old_kb = K_UNICODE;
    int fd = open(argv[1], O_RDWR | O_NOCTTY);
    if (fd < 0) {
        fprintf(stderr, "vtgfx: %s: %s (continuing without graphics mode)\n", argv[1], strerror(errno));
    } else if (ioctl(fd, KDGETMODE, &old_kd) < 0 || ioctl(fd, KDGKBMODE, &old_kb) < 0) {
        fprintf(stderr, "vtgfx: %s is not a virtual terminal (continuing without graphics mode)\n", argv[1]);
    } else {
        have_vt = 1;
        if (ioctl(fd, KDSETMODE, KD_GRAPHICS) < 0) perror("vtgfx: KDSETMODE");
        if (ioctl(fd, KDSKBMODE, K_OFF) < 0) perror("vtgfx: KDSKBMODE");
    }

    struct sigaction sa;
    memset(&sa, 0, sizeof sa);
    sa.sa_handler = forward;
    sigaction(SIGTERM, &sa, NULL);
    sigaction(SIGINT, &sa, NULL);
    sigaction(SIGHUP, &sa, NULL);

    child = fork();
    if (child == 0) {
        if (fd >= 0) close(fd);
        execvp(argv[2], argv + 2);
        fprintf(stderr, "vtgfx: %s: %s\n", argv[2], strerror(errno));
        _exit(127);
    }

    int status = 0, rc = 1;
    if (child < 0) {
        perror("vtgfx: fork");
    } else {
        while (waitpid(child, &status, 0) < 0 && errno == EINTR) {}
        rc = WIFEXITED(status) ? WEXITSTATUS(status) : 128 + WTERMSIG(status);
    }

    if (have_vt) {
        ioctl(fd, KDSKBMODE, old_kb);
        ioctl(fd, KDSETMODE, old_kd);
    }
    return rc;
}
