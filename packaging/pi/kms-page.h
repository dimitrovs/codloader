/*
 * Messages between the browser's output plugin (cog-platform-codloader.c)
 * and the display helper (kmsd.c), over a SOCK_SEQPACKET Unix socket.
 * Part of codloader; GPL-3.0-or-later.
 */
#ifndef CODLOADER_KMS_PAGE_H
#define CODLOADER_KMS_PAGE_H
#include <stdint.h>

enum {
    PAGE_FRAME = 1,     /* browser -> helper: show this buffer; dma-buf fds attached (one per plane) */
    PAGE_DONE = 2,      /* helper -> browser: the frame with this id is on screen (or was skipped) */
    PAGE_RELEASE = 3,   /* helper -> browser: the buffer with this id is no longer shown */
};

struct page_msg {
    uint32_t type;
    uint32_t width, height, format, n_planes;
    uint32_t strides[4], offsets[4];
    uint64_t modifier;
    uint64_t id;        /* the browser's name for the buffer; stable while the buffer lives */
};

#endif
