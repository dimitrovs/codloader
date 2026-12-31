/*
 * codloader-kms - display helper: owns the DRM/KMS device and composites
 * codloader's frames with the web browser's GPU-rendered page.
 *
 * Usage: codloader-kms <shm-file> [socket-path [drm-device]]
 *
 * codloader (Java) cannot issue DRM ioctls itself, so this small program is
 * its display. It becomes DRM master and drives two hardware planes:
 *
 *   UI plane (on top)   codloader's own frame, copied from a shared memory
 *                       file into dumb buffers. Opaque normally; in
 *                       translucent mode its alpha channel (premultiplied)
 *                       lets the page show through.
 *   page plane (below)  buffers rendered on the GPU by WPE WebKit in the
 *                       browser process, received as dma-buf file
 *                       descriptors over a Unix socket and scanned out
 *                       directly, with no copy.
 *
 * Control protocol with codloader (stdin/stdout, one byte each way):
 *   out: "KMS <width> <height>\n" once the display is set up
 *   'F'  present the shared frame; answered 'A' after it is on screen
 *   'T'  UI plane translucent (alpha used)      'O'  UI plane opaque
 *   'D'  dump the current page buffer to <shm-file>.page (testing)
 *   'S'  give up the display (drop DRM master)  'R'  take it back
 *   end of input: exit (the kernel restores the console)
 * Every command is answered 'A', or 'E' with a message on stderr.
 *
 * Page protocol (SOCK_SEQPACKET socket, see struct page_msg): the browser
 * sends PAGE_FRAME with the buffer's file descriptors attached; this program
 * answers PAGE_DONE when that frame is on screen and PAGE_RELEASE when an
 * earlier buffer is no longer shown.
 *
 * Part of codloader; GPL-3.0-or-later.
 */
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <signal.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <unistd.h>
#include <xf86drm.h>
#include <xf86drmMode.h>
#include "kms-page.h"

#define FMT_XRGB 0x34325258u
#define FMT_ARGB 0x34325241u

struct buf {
    uint32_t handle, fb_x, fb_a, pitch;
    uint8_t *map;
};

struct page {                 /* an imported browser buffer */
    uint64_t id;
    uint32_t fb, handles[4];
    int fd0;                  /* first plane's dma-buf, kept for 'D' */
    uint32_t w, h, pitch;
    int used;
};

struct props { uint32_t fb, crtc, sx, sy, sw, sh, cx, cy, cw, ch, zpos; };

static int fd = -1;
static uint32_t conn_id, crtc_id, crtc_index, w, h;
static uint32_t conn_crtc_prop, crtc_active_prop, crtc_mode_prop, mode_blob;
static drmModeModeInfo mode;
static uint32_t ui_plane, page_plane;
static struct props ui_p, page_p;
static struct buf bufs[2];
static int ui_front;                       /* UI buffer on screen */
static int translucent, suspended, need_modeset = 1;
static uint8_t *shm;

static struct page pages[8];
static struct page *page_shown, *page_next;   /* on screen / waiting for a commit */
static int client = -1, listener = -1;

/* what the commit in flight contains */
static int flip_pending, flip_ui, flip_ui_index;
static struct page *flip_page;
static int ui_waiting;                     /* an 'F' has not been answered yet */

static void die(const char *what) {
    fprintf(stderr, "codloader-kms: %s: %s\n", what, strerror(errno));
    exit(1);
}

static uint32_t prop_id(uint32_t obj, uint32_t type, const char *name, uint64_t *value) {
    drmModeObjectProperties *ps = drmModeObjectGetProperties(fd, obj, type);
    uint32_t id = 0;
    for (uint32_t i = 0; ps && i < ps->count_props && !id; i++) {
        drmModePropertyRes *p = drmModeGetProperty(fd, ps->props[i]);
        if (p && !strcmp(p->name, name)) {
            id = p->prop_id;
            if (value) *value = ps->prop_values[i];
            /* a read-only property cannot be part of a commit: report it as absent to setters */
            if (!value && (p->flags & DRM_MODE_PROP_IMMUTABLE)) id = 0;
        }
        if (p) drmModeFreeProperty(p);
    }
    if (ps) drmModeFreeObjectProperties(ps);
    return id;
}

static void plane_props(uint32_t plane, struct props *p) {
    p->fb = prop_id(plane, DRM_MODE_OBJECT_PLANE, "FB_ID", NULL);
    p->crtc = prop_id(plane, DRM_MODE_OBJECT_PLANE, "CRTC_ID", NULL);
    p->sx = prop_id(plane, DRM_MODE_OBJECT_PLANE, "SRC_X", NULL);
    p->sy = prop_id(plane, DRM_MODE_OBJECT_PLANE, "SRC_Y", NULL);
    p->sw = prop_id(plane, DRM_MODE_OBJECT_PLANE, "SRC_W", NULL);
    p->sh = prop_id(plane, DRM_MODE_OBJECT_PLANE, "SRC_H", NULL);
    p->cx = prop_id(plane, DRM_MODE_OBJECT_PLANE, "CRTC_X", NULL);
    p->cy = prop_id(plane, DRM_MODE_OBJECT_PLANE, "CRTC_Y", NULL);
    p->cw = prop_id(plane, DRM_MODE_OBJECT_PLANE, "CRTC_W", NULL);
    p->ch = prop_id(plane, DRM_MODE_OBJECT_PLANE, "CRTC_H", NULL);
    p->zpos = prop_id(plane, DRM_MODE_OBJECT_PLANE, "zpos", NULL);
}

static void make_buf(struct buf *b) {
    struct drm_mode_create_dumb c = { .width = w, .height = h, .bpp = 32 };
    if (drmIoctl(fd, DRM_IOCTL_MODE_CREATE_DUMB, &c) < 0) die("create dumb buffer");
    b->handle = c.handle; b->pitch = c.pitch;
    uint32_t handles[4] = { c.handle }, pitches[4] = { c.pitch }, offsets[4] = { 0 };
    if (drmModeAddFB2(fd, w, h, FMT_XRGB, handles, pitches, offsets, &b->fb_x, 0) < 0) die("add framebuffer");
    if (drmModeAddFB2(fd, w, h, FMT_ARGB, handles, pitches, offsets, &b->fb_a, 0) < 0) die("add alpha framebuffer");
    struct drm_mode_map_dumb m = { .handle = c.handle };
    if (drmIoctl(fd, DRM_IOCTL_MODE_MAP_DUMB, &m) < 0) die("map dumb buffer");
    b->map = mmap(NULL, c.size, PROT_READ | PROT_WRITE, MAP_SHARED, fd, m.offset);
    if (b->map == MAP_FAILED) die("mmap dumb buffer");
    memset(b->map, 0, c.size);
}

/* A connected connector, a CRTC for it, and two planes on that CRTC. */
static void pick_output(void) {
    drmModeRes *res = drmModeGetResources(fd);
    if (!res) die("get resources");
    for (int i = 0; i < res->count_connectors && !conn_id; i++) {
        drmModeConnector *c = drmModeGetConnector(fd, res->connectors[i]);
        if (!c) continue;
        if (c->connection == DRM_MODE_CONNECTED && c->count_modes > 0) {
            mode = c->modes[0];
            for (int m = 0; m < c->count_modes; m++)
                if (c->modes[m].type & DRM_MODE_TYPE_PREFERRED) { mode = c->modes[m]; break; }
            drmModeEncoder *e = c->encoder_id ? drmModeGetEncoder(fd, c->encoder_id) : NULL;
            if (e && e->crtc_id) crtc_id = e->crtc_id;
            if (e) drmModeFreeEncoder(e);
            for (int k = 0; !crtc_id && k < c->count_encoders; k++) {
                e = drmModeGetEncoder(fd, c->encoders[k]);
                if (!e) continue;
                for (int j = 0; j < res->count_crtcs; j++)
                    if (e->possible_crtcs & (1u << j)) { crtc_id = res->crtcs[j]; break; }
                drmModeFreeEncoder(e);
            }
            if (crtc_id) conn_id = c->connector_id;
        }
        drmModeFreeConnector(c);
    }
    if (!conn_id) { fprintf(stderr, "codloader-kms: no connected display\n"); exit(1); }
    for (int j = 0; j < res->count_crtcs; j++) if (res->crtcs[j] == crtc_id) crtc_index = j;
    drmModeFreeResources(res);

    drmModePlaneRes *pr = drmModeGetPlaneResources(fd);
    if (!pr) die("get planes");
    for (uint32_t i = 0; i < pr->count_planes; i++) {
        drmModePlane *p = drmModeGetPlane(fd, pr->planes[i]);
        if (!p) continue;
        uint64_t type = 0;
        prop_id(p->plane_id, DRM_MODE_OBJECT_PLANE, "type", &type);
        if (p->possible_crtcs & (1u << crtc_index)) {
            if (type == DRM_PLANE_TYPE_PRIMARY && !page_plane) page_plane = p->plane_id;
            else if (type == DRM_PLANE_TYPE_OVERLAY && !ui_plane) ui_plane = p->plane_id;
        }
        drmModeFreePlane(p);
    }
    drmModeFreePlaneResources(pr);
    if (!page_plane || !ui_plane) { fprintf(stderr, "codloader-kms: need a primary and an overlay plane\n"); exit(1); }
    plane_props(ui_plane, &ui_p);
    plane_props(page_plane, &page_p);
    conn_crtc_prop = prop_id(conn_id, DRM_MODE_OBJECT_CONNECTOR, "CRTC_ID", NULL);
    crtc_active_prop = prop_id(crtc_id, DRM_MODE_OBJECT_CRTC, "ACTIVE", NULL);
    crtc_mode_prop = prop_id(crtc_id, DRM_MODE_OBJECT_CRTC, "MODE_ID", NULL);
}

static void set_plane(drmModeAtomicReq *r, uint32_t plane, struct props *p, uint32_t fb, uint32_t sw, uint32_t sh, uint64_t z) {
    drmModeAtomicAddProperty(r, plane, p->fb, fb);
    drmModeAtomicAddProperty(r, plane, p->crtc, fb ? crtc_id : 0);
    if (!fb) return;
    drmModeAtomicAddProperty(r, plane, p->sx, 0);
    drmModeAtomicAddProperty(r, plane, p->sy, 0);
    drmModeAtomicAddProperty(r, plane, p->sw, (uint64_t) sw << 16);
    drmModeAtomicAddProperty(r, plane, p->sh, (uint64_t) sh << 16);
    drmModeAtomicAddProperty(r, plane, p->cx, 0);
    drmModeAtomicAddProperty(r, plane, p->cy, 0);
    drmModeAtomicAddProperty(r, plane, p->cw, w);
    drmModeAtomicAddProperty(r, plane, p->ch, h);
    if (p->zpos) drmModeAtomicAddProperty(r, plane, p->zpos, z);
}

/* Put the given UI buffer and page on screen; the flip event reports completion. */
static int commit(int ui_index, struct page *page) {
    drmModeAtomicReq *r = drmModeAtomicAlloc();
    uint32_t flags = DRM_MODE_PAGE_FLIP_EVENT | DRM_MODE_ATOMIC_NONBLOCK;
    if (need_modeset) {
        drmModeAtomicAddProperty(r, conn_id, conn_crtc_prop, crtc_id);
        drmModeAtomicAddProperty(r, crtc_id, crtc_mode_prop, mode_blob);
        drmModeAtomicAddProperty(r, crtc_id, crtc_active_prop, 1);
        flags |= DRM_MODE_ATOMIC_ALLOW_MODESET;
    }
    /* the page is only shown under a translucent UI; an opaque UI hides it anyway */
    struct page *shown = translucent ? page : NULL;
    set_plane(r, page_plane, &page_p, shown ? shown->fb : 0, shown ? shown->w : 0, shown ? shown->h : 0, 0);
    set_plane(r, ui_plane, &ui_p, translucent ? bufs[ui_index].fb_a : bufs[ui_index].fb_x, w, h, 1);
    int ret = drmModeAtomicCommit(fd, r, flags, NULL);
    drmModeAtomicFree(r);
    if (ret < 0) {
        static int complaints;
        if (complaints++ < 5)
            fprintf(stderr, "codloader-kms: commit (ui %s, page %s %ux%u): %s\n", translucent ? "alpha" : "opaque",
                    shown ? "yes" : "no", shown ? shown->w : 0, shown ? shown->h : 0, strerror(errno));
        return -1;
    }
    need_modeset = 0;
    flip_pending = 1;
    return 0;
}

static void reply(char c) { if (write(1, &c, 1) != 1) exit(0); }

static void send_page(uint32_t type, uint64_t id) {
    if (client < 0) return;
    struct page_msg m = { .type = type, .id = id };
    send(client, &m, sizeof m, MSG_NOSIGNAL);
}

static void free_page(struct page *p) {
    if (!p->used) return;
    if (p->fb) drmModeRmFB(fd, p->fb);
    for (int i = 0; i < 4; i++) {
        int dup = 0;
        for (int j = 0; j < i; j++) dup |= p->handles[j] == p->handles[i];
        if (p->handles[i] && !dup) { struct drm_gem_close c = { .handle = p->handles[i] }; drmIoctl(fd, DRM_IOCTL_GEM_CLOSE, &c); }
    }
    if (p->fd0 >= 0) close(p->fd0);
    memset(p, 0, sizeof *p);
}

/* Start a commit if there is something new and none is in flight. */
static void pump(void) {
    if (flip_pending || suspended) return;
    int ui = ui_waiting, pg = page_next != NULL && translucent;
    if (!ui && !pg && !need_modeset) return;
    int index = ui_front;
    if (ui) {
        index = 1 - ui_front;
        for (uint32_t y = 0; y < h; y++)
            memcpy(bufs[index].map + (size_t) y * bufs[index].pitch, shm + (size_t) y * w * 4, (size_t) w * 4);
    }
    struct page *page = pg ? page_next : page_shown;
    if (commit(index, page) < 0) {
        if (ui) { ui_waiting = 0; reply('E'); }
        if (pg) { send_page(PAGE_DONE, page_next->id); send_page(PAGE_RELEASE, page_next->id); page_next = NULL; }
        return;
    }
    flip_ui = ui; flip_ui_index = index; flip_page = pg ? page_next : NULL;
    if (pg) page_next = NULL;
}

static void on_flip(int f, unsigned seq, unsigned sec, unsigned usec, void *data) {
    (void) f; (void) seq; (void) sec; (void) usec; (void) data;
    flip_pending = 0;
    if (flip_ui) { ui_front = flip_ui_index; ui_waiting = 0; reply('A'); }
    if (flip_page) {
        struct page *old = page_shown;
        page_shown = flip_page;
        send_page(PAGE_DONE, page_shown->id);
        if (old && old != page_shown) send_page(PAGE_RELEASE, old->id);
    }
    flip_ui = 0; flip_page = NULL;
}

static void drop_client(void) {
    if (client >= 0) close(client);
    client = -1;
    page_next = NULL;
    /* stop showing the page before its buffers go away */
    if (page_shown && !suspended) {
        page_shown = NULL;
        drmModeAtomicReq *r = drmModeAtomicAlloc();
        set_plane(r, page_plane, &page_p, 0, 0, 0, 0);
        drmModeAtomicCommit(fd, r, 0, NULL);     /* blocking; any flip in flight has finished or fails harmlessly */
        drmModeAtomicFree(r);
    }
    page_shown = NULL;
    for (int i = 0; i < 8; i++) free_page(&pages[i]);
}

static void on_page_frame(struct page_msg *m, int *fds, int nfds) {
    struct page *p = NULL;
    for (int i = 0; i < 8; i++) if (pages[i].used && pages[i].id == m->id) p = &pages[i];
    if (!p) {
        for (int i = 0; i < 8 && !p; i++) if (!pages[i].used) p = &pages[i];
        if (!p) {                                  /* table full: drop buffers that are not on screen */
            for (int i = 0; i < 8; i++) if (&pages[i] != page_shown && &pages[i] != flip_page) free_page(&pages[i]);
            for (int i = 0; i < 8 && !p; i++) if (!pages[i].used) p = &pages[i];
        }
        if (!p || nfds < (int) m->n_planes || m->n_planes < 1 || m->n_planes > 4) goto fail;
        memset(p, 0, sizeof *p);
        p->fd0 = -1;
        uint64_t mods[4] = { 0 };
        for (uint32_t i = 0; i < m->n_planes; i++) {
            if (drmPrimeFDToHandle(fd, fds[i], &p->handles[i]) < 0) { fprintf(stderr, "codloader-kms: import page buffer: %s\n", strerror(errno)); goto fail; }
            mods[i] = m->modifier;
        }
        int ret = -1;
        if (m->modifier != 0x00ffffffffffffffULL /* DRM_FORMAT_MOD_INVALID */)
            ret = drmModeAddFB2WithModifiers(fd, m->width, m->height, m->format, p->handles, m->strides, m->offsets, mods, &p->fb, DRM_MODE_FB_MODIFIERS);
        if (ret < 0) ret = drmModeAddFB2(fd, m->width, m->height, m->format, p->handles, m->strides, m->offsets, &p->fb, 0);
        if (ret < 0) { fprintf(stderr, "codloader-kms: page framebuffer (%ux%u %.4s): %s\n", m->width, m->height, (char *) &m->format, strerror(errno)); p->used = 1; free_page(p); p = NULL; goto fail; }
        p->used = 1; p->id = m->id; p->w = m->width; p->h = m->height; p->pitch = m->strides[0];
        fprintf(stderr, "codloader-kms: page buffer %llu: %ux%u %.4s modifier 0x%llx planes %u pitch %u\n",
                (unsigned long long) m->id, m->width, m->height, (char *) &m->format, (unsigned long long) m->modifier, m->n_planes, m->strides[0]);
        p->fd0 = dup(fds[0]);
    }
    for (int i = 0; i < nfds; i++) close(fds[i]);
    if (page_next && page_next != p) { send_page(PAGE_DONE, page_next->id); send_page(PAGE_RELEASE, page_next->id); }   /* superseded */
    page_next = p;
    if (!translucent) {
        /* hidden behind an opaque UI: keep the browser ticking without showing it */
        struct page *old = page_shown;
        page_shown = p; page_next = NULL;
        send_page(PAGE_DONE, p->id);
        if (old && old != p) send_page(PAGE_RELEASE, old->id);
    }
    return;
fail:
    for (int i = 0; i < nfds; i++) close(fds[i]);
    send_page(PAGE_DONE, m->id);
    send_page(PAGE_RELEASE, m->id);
}

static void read_client(void) {
    struct page_msg m;
    char ctl[CMSG_SPACE(sizeof(int) * 4)];
    struct iovec iov = { &m, sizeof m };
    struct msghdr msg = { .msg_iov = &iov, .msg_iovlen = 1, .msg_control = ctl, .msg_controllen = sizeof ctl };
    ssize_t n = recvmsg(client, &msg, MSG_CMSG_CLOEXEC);
    if (n <= 0) { drop_client(); return; }
    int fds[4], nfds = 0;
    for (struct cmsghdr *c = CMSG_FIRSTHDR(&msg); c; c = CMSG_NXTHDR(&msg, c))
        if (c->cmsg_level == SOL_SOCKET && c->cmsg_type == SCM_RIGHTS) {
            nfds = (c->cmsg_len - CMSG_LEN(0)) / sizeof(int);
            if (nfds > 4) nfds = 4;
            memcpy(fds, CMSG_DATA(c), nfds * sizeof(int));
        }
    if (n == sizeof m && m.type == PAGE_FRAME) on_page_frame(&m, fds, nfds);
    else for (int i = 0; i < nfds; i++) close(fds[i]);
}

static void dump_page(const char *base) {
    struct page *p = page_shown;
    char path[512];
    snprintf(path, sizeof path, "%s.page", base);
    if (!p || p->fd0 < 0) { fprintf(stderr, "codloader-kms: no page to dump\n"); reply('E'); return; }
    size_t len = (size_t) p->pitch * p->h;
    void *map = mmap(NULL, len, PROT_READ, MAP_SHARED, p->fd0, 0);
    int out = open(path, O_WRONLY | O_CREAT | O_TRUNC, 0600);
    if (map == MAP_FAILED || out < 0) { fprintf(stderr, "codloader-kms: dump: %s\n", strerror(errno)); reply('E'); }
    else {
        ssize_t n = write(out, map, len);
        fprintf(stderr, "codloader-kms: page %ux%u pitch %u dumped to %s (%zd bytes)\n", p->w, p->h, p->pitch, path, n);
        reply('A');
    }
    if (map != MAP_FAILED) munmap(map, len);
    if (out >= 0) close(out);
}

int main(int argc, char **argv) {
    if (argc < 2) { fprintf(stderr, "usage: %s <shm-file> [socket-path [drm-device]]\n", argv[0]); return 2; }
    const char *sock = argc > 2 ? argv[2] : "";
    const char *dev = argc > 3 ? argv[3] : "/dev/dri/card0";
    signal(SIGPIPE, SIG_IGN);
    fd = open(dev, O_RDWR | O_CLOEXEC);
    if (fd < 0) die(dev);
    if (drmSetClientCap(fd, DRM_CLIENT_CAP_UNIVERSAL_PLANES, 1) < 0 || drmSetClientCap(fd, DRM_CLIENT_CAP_ATOMIC, 1) < 0) die("atomic modesetting");
    pick_output();
    w = mode.hdisplay; h = mode.vdisplay;
    if (drmModeCreatePropertyBlob(fd, &mode, sizeof mode, &mode_blob) < 0) die("mode blob");
    make_buf(&bufs[0]);
    make_buf(&bufs[1]);

    size_t frame = (size_t) w * h * 4;
    int sfd = open(argv[1], O_RDWR | O_CREAT | O_TRUNC, 0600);
    if (sfd < 0 || ftruncate(sfd, frame) < 0) die(argv[1]);
    shm = mmap(NULL, frame, PROT_READ | PROT_WRITE, MAP_SHARED, sfd, 0);
    if (shm == MAP_FAILED) die("mmap shared frame");

    if (*sock) {
        struct sockaddr_un a = { .sun_family = AF_UNIX };
        strncpy(a.sun_path, sock, sizeof a.sun_path - 1);
        unlink(sock);
        listener = socket(AF_UNIX, SOCK_SEQPACKET | SOCK_CLOEXEC, 0);
        if (listener < 0 || bind(listener, (struct sockaddr *) &a, sizeof a) < 0 || listen(listener, 1) < 0) die(sock);
    }

    /* first frame: black, and it performs the mode set */
    if (commit(0, NULL) < 0) { fprintf(stderr, "codloader-kms: cannot take the display (is another program using it?)\n"); return 1; }
    printf("KMS %u %u\n", w, h);
    fflush(stdout);
    fprintf(stderr, "codloader-kms: %s %ux%u@%u, UI plane %u (zpos %s) over page plane %u (zpos %s)\n", dev, w, h, mode.vrefresh,
            ui_plane, ui_p.zpos ? "set" : "fixed", page_plane, page_p.zpos ? "set" : "fixed");

    drmEventContext ev = { .version = 2, .page_flip_handler = on_flip };
    for (;;) {
        struct pollfd p[4] = {
            { .fd = ui_waiting ? -1 : 0, .events = POLLIN },   /* one command at a time */
            { .fd = fd, .events = POLLIN },
            { .fd = client < 0 ? listener : -1, .events = POLLIN },
            { .fd = client, .events = POLLIN },
        };
        int n = poll(p, 4, flip_pending ? 1000 : -1);
        if (n < 0) { if (errno == EINTR) continue; die("poll"); }
        if (n == 0 && flip_pending) {               /* lost flip event: do not hang the callers */
            on_flip(0, 0, 0, 0, NULL);
        }
        if (p[1].revents & POLLIN) drmHandleEvent(fd, &ev);
        if (p[2].revents & POLLIN) client = accept4(listener, NULL, NULL, SOCK_CLOEXEC);
        if (p[3].revents & (POLLIN | POLLHUP | POLLERR)) read_client();
        if (p[0].revents & (POLLIN | POLLHUP)) {
            char cmd;
            if (read(0, &cmd, 1) != 1) break;
            switch (cmd) {
                case 'F': if (suspended) reply('A'); else ui_waiting = 1; break;
                case 'T': case 'O':
                    translucent = cmd == 'T';
                    if (!translucent && page_next) { send_page(PAGE_DONE, page_next->id); send_page(PAGE_RELEASE, page_next->id); page_next = NULL; }
                    reply('A');
                    break;
                case 'D': dump_page(argv[1]); break;
                case 'S':
                    if (!suspended && drmDropMaster(fd) < 0) { fprintf(stderr, "codloader-kms: drop master: %s\n", strerror(errno)); reply('E'); }
                    else { suspended = 1; reply('A'); }
                    break;
                case 'R':
                    if (suspended) {
                        int ok = -1;
                        for (int i = 0; i < 50 && ok < 0; i++) { ok = drmSetMaster(fd); if (ok < 0) usleep(100000); }
                        if (ok < 0) { fprintf(stderr, "codloader-kms: resume: %s\n", strerror(errno)); reply('E'); break; }
                        suspended = 0; need_modeset = 1;
                    }
                    reply('A');
                    break;
                case '\n': break;
                default: reply('E');
            }
        }
        pump();
    }
    return 0;
}
